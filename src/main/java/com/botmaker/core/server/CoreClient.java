// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.cli.engine.GlueEdit;
import com.botmaker.core.CoreJson;
import com.botmaker.core.dashboard.DashboardAccess;
import com.botmaker.core.edit.Edit;
import com.botmaker.core.edit.EditRequest;
import com.botmaker.core.edit.EditResult;
import com.botmaker.core.edit.HistoryStep;
import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.pilot.PilotState;
import com.botmaker.core.pilot.transport.TransportKind;
import com.botmaker.core.plugin.PluginWrite;
import com.botmaker.core.run.claims.SeveralAsk;
import com.botmaker.core.run.trial.TrialAsk;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * A client of the core's process: each ask is one {@link Request} over its {@link ChannelClient}, answered in turn,
 * and every change of the project it is attached to reaches {@code told}, the client's own asks' changes too, before
 * their answers. Studio's editor speaks to the core through this from the plan's phase 10a1.
 */
public final class CoreClient implements AutoCloseable {

    /** How long an open may take: its libraries may have to be downloaded. */
    static final Duration OPEN_TIMEOUT = Duration.ofMinutes(10);
    /** How long any other ask may take before the core is treated as gone. */
    static final Duration ANSWER_TIMEOUT = Duration.ofMinutes(1);
    /** A start of the pilot waits up to 90 s in the core for its tunnel. */
    static final Duration PILOT_START_TIMEOUT = Duration.ofSeconds(100);
    /** How long a start of several runs may take: it compiles and builds the run's classpath before any starts. */
    static final Duration SEVERAL_TIMEOUT = Duration.ofMinutes(5);
    /** Reads {@link DashboardAccess#KEY_PATH}'s answer, plain JSON outside the protocol. */
    private static final ObjectMapper LINK = new ObjectMapper();

    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, CompletableFuture<EditResult>> waiting = new ConcurrentHashMap<>();
    /** What a start of several runs this client asked for was told to have started, until its answer is read. */
    private final Map<String, Optional<CoreEvent.RunsStarted>> several = new ConcurrentHashMap<>();
    private final CoreLauncher.Address at;
    private volatile Consumer<PilotState> pilotWatcher;
    private volatile ChannelClient channel;
    private volatile boolean ended;

    private CoreClient(CoreLauncher.Address at) {
        this.at = at;
    }

    /**
     * Opens a channel to the core at {@code at} as a client of {@code version}. {@code told} hears each change on the
     * channel's one reader thread; {@code ended} runs once when the channel ends, by either side.
     *
     * @throws CoreLauncher.Refused when the core is of another version
     */
    public static CoreClient connect(CoreLauncher.Address at, String version, Consumer<CoreEvent> told,
                                     Runnable ended) throws IOException {
        return connect(at, version, told, call -> { }, ended);
    }

    /**
     * As {@link #connect(CoreLauncher.Address, String, Consumer, Runnable)}, with {@code called} hearing each call the
     * core makes of this client's tools ({@link Reply.Call}), on the reader thread: it answers with {@link #called}
     * from another, since the answer is read on this one.
     */
    public static CoreClient connect(CoreLauncher.Address at, String version, Consumer<CoreEvent> told,
                                     Consumer<Reply.Call> called, Runnable ended) throws IOException {
        CoreClient client = new CoreClient(at);
        client.channel = ChannelClient.open(at, version, text -> client.received(text, told, called), () -> {
            client.ended = true;
            client.failWaiting();
            ended.run();
        });
        return client;
    }

    /** Attaches to the project in {@code project}, which the core opens when no client has. */
    public EditResult open(Path project) throws IOException {
        return ask(new Request.Open(ids.incrementAndGet(), project.toAbsolutePath().normalize().toString()),
                OPEN_TIMEOUT);
    }

    /**
     * The plugin project in {@code plugin} opened when it is not, and its view told to this channel now and after each
     * read as {@link CoreEvent.PluginViewed}; see {@link Request.PluginLook}.
     */
    public EditResult pluginLook(Path plugin) throws IOException {
        return ask(new Request.PluginLook(ids.incrementAndGet(), plugin.toAbsolutePath().normalize().toString()),
                OPEN_TIMEOUT);
    }

    /** {@code edits} made on the open plugin in {@code plugin}, as read at {@code seenVersion}; see {@link Request.PluginEdit}. */
    public EditResult pluginEdit(Path plugin, List<GlueEdit> edits, long seenVersion) throws IOException {
        return ask(new Request.PluginEdit(ids.incrementAndGet(), plugin.toAbsolutePath().normalize().toString(), edits,
                seenVersion), OPEN_TIMEOUT);
    }

    /**
     * The open plugin in {@code plugin} tried in the bot in {@code bot}, or its try ended when {@code bot} is empty; see
     * {@link Request.PluginTry}.
     */
    public EditResult pluginTry(Path plugin, Optional<Path> bot) throws IOException {
        return ask(new Request.PluginTry(ids.incrementAndGet(), plugin.toAbsolutePath().normalize().toString(),
                bot.map(b -> b.toAbsolutePath().normalize().toString()).orElse("")), OPEN_TIMEOUT);
    }

    /** The showcase bot of the open plugin in {@code plugin}, made and bound; see {@link Request.PluginShowcase}. */
    public EditResult pluginShowcase(Path plugin) throws IOException {
        return ask(new Request.PluginShowcase(ids.incrementAndGet(), plugin.toAbsolutePath().normalize().toString()),
                OPEN_TIMEOUT);
    }

    /** Makes {@code file}, by its path below the bot's source root, the open file. */
    public EditResult show(String file) throws IOException {
        return ask(new Request.Show(ids.incrementAndGet(), file), ANSWER_TIMEOUT);
    }

    public EditResult apply(EditRequest request) throws IOException {
        return ask(new Request.Apply(ids.incrementAndGet(), request), ANSWER_TIMEOUT);
    }

    public EditResult userEdit(Edit edit) throws IOException {
        return ask(new Request.UserEdit(ids.incrementAndGet(), edit), ANSWER_TIMEOUT);
    }

    public EditResult step(HistoryStep step) throws IOException {
        return ask(new Request.Step(ids.incrementAndGet(), step), ANSWER_TIMEOUT);
    }

    /** Review's Undo of a refactor's change to {@code function}; see {@link Request.Restore}. */
    public EditResult restore(String file, String function, List<String> entries) throws IOException {
        return ask(new Request.Restore(ids.incrementAndGet(), file, function, entries), ANSWER_TIMEOUT);
    }

    /** The MCP tools this client serves through the core from now on, each as its JSON; see {@link Request.Tools}. */
    public EditResult tools(List<String> tools, boolean admits) throws IOException {
        return ask(new Request.Tools(ids.incrementAndGet(), tools, admits), ANSWER_TIMEOUT);
    }

    /** Every MCP call the core serves told to this client from now on, the kept ones first; see {@link Request.WatchCalls}. */
    public EditResult watchCalls() throws IOException {
        return ask(new Request.WatchCalls(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** This client's answer, an MCP result as its JSON, to the core's call {@code call}; see {@link Reply.Call}. */
    public EditResult called(long call, String result) throws IOException {
        return ask(new Request.Called(ids.incrementAndGet(), call, result), ANSWER_TIMEOUT);
    }

    /** A write of the bot's values a client's plugin asked for; see {@link Request.PluginWriting}. */
    public EditResult pluginWrite(PluginWrite write) throws IOException {
        return ask(new Request.PluginWriting(ids.incrementAndGet(), write), ANSWER_TIMEOUT);
    }

    /** A plugin's writes made in the core as one step, or none; see {@link Request.Together}. */
    public EditResult together(String label, List<PluginWrite> writes) throws IOException {
        return ask(new Request.Together(ids.incrementAndGet(), label, writes), togetherTimeout(writes.size()));
    }

    /**
     * How long a together of {@code writes} may take to answer: a write's minute, and a second more for each, so a
     * long one is not given up on while the core still makes it.
     */
    public static Duration togetherTimeout(int writes) {
        return ANSWER_TIMEOUT.plusSeconds(Math.max(0, writes));
    }

    /** Opens ({@code open}) or ends a plugin's batch; see {@link Request.Batch}. */
    public EditResult batch(String label, boolean open) throws IOException {
        return ask(new Request.Batch(ids.incrementAndGet(), label, open), ANSWER_TIMEOUT);
    }

    /**
     * The project's libraries changed; given as long as an open, since Maven may download. What they resolved to is
     * told as {@code LibrariesResolved} before the answer.
     */
    public EditResult reload() throws IOException {
        return ask(new Request.Reload(ids.incrementAndGet()), OPEN_TIMEOUT);
    }

    /** A client's plugin restarts its run {@code entry} on its rebuilt jar; see {@link Request.DevReload}. */
    public EditResult devReload(String groupId, String artifactId, String entry) throws IOException {
        return ask(new Request.DevReload(ids.incrementAndGet(), groupId, artifactId, entry), OPEN_TIMEOUT);
    }

    /**
     * Links {@code bot} ({@code groupId:artifactId}) at {@code version} as {@code name}, blank for the default; see
     * {@link Request.LinkBot}.
     */
    public EditResult linkBot(String bot, String version, String name) throws IOException {
        return ask(new Request.LinkBot(ids.incrementAndGet(), bot, version, name), OPEN_TIMEOUT);
    }

    /** Removes the link {@code name}; see {@link Request.UnlinkBot}. */
    public EditResult unlinkBot(String name) throws IOException {
        return ask(new Request.UnlinkBot(ids.incrementAndGet(), name), OPEN_TIMEOUT);
    }

    /** Moves the link {@code name} to {@code version}; see {@link Request.ApplyUpdate}. */
    public EditResult applyUpdate(String name, String version) throws IOException {
        return ask(new Request.ApplyUpdate(ids.incrementAndGet(), name, version), OPEN_TIMEOUT);
    }

    public EditResult compile() throws IOException {
        return ask(new Request.Compile(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** ▶ Run, dealt the dealer's pick. */
    public EditResult run() throws IOException {
        return run(List.of());
    }

    /** ▶ Run, its row dealt with {@code pins} (empty: the dealer's pick). */
    public EditResult run(List<String> pins) throws IOException {
        return ask(new Request.Run(ids.incrementAndGet(), pins), ANSWER_TIMEOUT);
    }

    /**
     * Compiles once and starts the runs {@code ask} asks for, each dealt a row of its pools, or counts them
     * ({@link Request.RunSeveral}); answers what started, which every client is told too.
     *
     * @throws IllegalArgumentException with why none started
     */
    public CoreEvent.RunsStarted runSeveral(SeveralAsk ask) throws IOException {
        String token = UUID.randomUUID().toString();
        return started(token, new Request.RunSeveral(ids.incrementAndGet(), ask, token));
    }

    /**
     * Starts the runs {@code ask} asks for of the bot in {@code bot}, open or not, opening nothing
     * ({@link Request.StartRuns}, Home's run page); answers what started.
     *
     * @throws IllegalArgumentException with why none started
     */
    public CoreEvent.RunsStarted startRuns(Path bot, SeveralAsk ask) throws IOException {
        String token = UUID.randomUUID().toString();
        return started(token, new Request.StartRuns(ids.incrementAndGet(), bot.toAbsolutePath().normalize().toString(),
                ask, token));
    }

    private CoreEvent.RunsStarted started(String token, Request request) throws IOException {
        several.put(token, Optional.empty());
        try {
            EditResult result = ask(request, SEVERAL_TIMEOUT);
            if (result instanceof EditResult.Refused refused) throw new IllegalArgumentException(refused.reason());
            // Told before the answer, on the one reader thread: there by now when it was told at all.
            return several.get(token).orElseThrow(() ->
                    new IllegalArgumentException("The runs were stopped before they started."));
        } finally {
            several.remove(token);
        }
    }

    /**
     * A plugin's declared run, with {@code arguments} as {@code RunEntry.arguments} gave them ({@code ""}: none), its
     * row dealt with {@code pins} (empty: the dealer's pick).
     */
    public EditResult runEntry(String title, String mainClass, String arguments, List<String> pins)
            throws IOException {
        return ask(new Request.RunEntry(ids.incrementAndGet(), title, mainClass, arguments, pins), ANSWER_TIMEOUT);
    }

    /** A ▶ Try, planned by the core; see {@link Request.Try}. */
    public EditResult tryOut(TrialAsk trial) throws IOException {
        return ask(new Request.Try(ids.incrementAndGet(), trial), ANSWER_TIMEOUT);
    }

    /** Starts a debug session; see {@link Request.Debug}. */
    public EditResult debug(boolean follow, Map<String, Set<String>> breakpoints) throws IOException {
        return ask(new Request.Debug(ids.incrementAndGet(), follow, breakpoints), ANSWER_TIMEOUT);
    }

    public EditResult stop() throws IOException {
        return ask(new Request.Stop(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** Turns the recording of the run that goes, else of the next one; see {@link Request.Record}. */
    public EditResult record(boolean on, CoreEvent.Recording.Look look) throws IOException {
        return ask(new Request.Record(ids.incrementAndGet(), on, look), ANSWER_TIMEOUT);
    }

    /** The user's answer to the running bot's question {@code asked}. */
    public EditResult answer(long asked, String value) throws IOException {
        return ask(new Request.Answer(ids.incrementAndGet(), asked, value), ANSWER_TIMEOUT);
    }

    public EditResult debugging(Request.Debugging.Step step) throws IOException {
        return ask(new Request.Debugging(ids.incrementAndGet(), step), ANSWER_TIMEOUT);
    }

    /** Detaches from the project; the channel stays open for another. */
    public EditResult leave() throws IOException {
        return leave(false);
    }

    /** Studio shows this client's bot now, or left it for another or Home ({@link Request.Shown}). */
    public EditResult shown(boolean shown) throws IOException {
        return ask(new Request.Shown(ids.incrementAndGet(), shown), ANSWER_TIMEOUT);
    }

    /** {@link #leave()}, the bot running now kept going when {@code keepRun} ({@link Request.Close}). */
    public EditResult leave(boolean keepRun) throws IOException {
        return ask(new Request.Close(ids.incrementAndGet(), keepRun), ANSWER_TIMEOUT);
    }

    /**
     * A link to the core's dashboard for a browser, which cannot send the token: its one-time key is good once, within
     * {@link DashboardAccess#KEY_LIFE}, so ask for a new one each time it is opened.
     */
    public URI dashboardLink() throws IOException {
        HttpRequest request = HttpRequest.newBuilder(at.uri(DashboardAccess.KEY_PATH))
                .header("Authorization", "Bearer " + at.token()).timeout(ANSWER_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        try {
            HttpResponse<String> answer = CoreLauncher.HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("The core gave no dashboard link: HTTP " + answer.statusCode());
            }
            URI link = URI.create(LINK.readTree(answer.body()).path("url").asText());
            if (!link.isAbsolute()) throw new IOException("The core gave no dashboard link: " + answer.body());
            return link;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        } catch (IllegalArgumentException e) {
            throw new IOException("The core's dashboard link is not a link", e);
        }
    }

    /**
     * Hears the Remote Pilot's state now and at each change, on the reader thread, until this client closes; one
     * watcher per client. The state holds the pairing link: show it only to the user.
     */
    public EditResult watchPilot(Consumer<PilotState> watcher) throws IOException {
        pilotWatcher = watcher;
        return ask(new Request.PilotWatch(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** Brings the pilot up over {@code transport} (the remembered way when null); answered once it settled. */
    public EditResult startPilot(TransportKind transport) throws IOException {
        return ask(new Request.PilotStart(ids.incrementAndGet(), transport), PILOT_START_TIMEOUT);
    }

    public EditResult stopPilot() throws IOException {
        return ask(new Request.PilotStop(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** Revokes the pilot's pairing token. */
    public EditResult resetPilot() throws IOException {
        return ask(new Request.PilotReset(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /**
     * Starts the open bot's game in a private display for the pilot; refused with why not, accepted when it is under
     * way, and the outcome follows in the pilot's state ({@link PilotState#background()}).
     */
    public EditResult startBackground() throws IOException {
        return ask(new Request.PilotBackgroundStart(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** Takes the private display down. */
    public EditResult stopBackground() throws IOException {
        return ask(new Request.PilotBackgroundStop(ids.incrementAndGet()), ANSWER_TIMEOUT);
    }

    /** Disconnects the phone {@code phone} (its id in the pilot's state). */
    public EditResult disconnectPhone(String phone) throws IOException {
        return ask(new Request.PilotDisconnect(ids.incrementAndGet(), phone), ANSWER_TIMEOUT);
    }

    public boolean isOpen() {
        return !ended && channel.isOpen();
    }

    @Override
    public void close() {
        channel.close();
    }

    private EditResult ask(Request request, Duration timeout) throws IOException {
        CompletableFuture<EditResult> answer = new CompletableFuture<>();
        waiting.put(request.id(), answer);
        try {
            if (ended) throw new IOException("The core stopped.");
            channel.send(CoreJson.write(request));
            return answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("The core did not answer in " + timeout.toSeconds() + " s.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        } finally {
            waiting.remove(request.id());
        }
    }

    private void received(String text, Consumer<CoreEvent> told, Consumer<Reply.Call> called) {
        switch (CoreJson.read(text, Reply.class)) {
            case Reply.Answer answer -> {
                CompletableFuture<EditResult> asked = waiting.get(answer.id());
                if (asked != null) asked.complete(answer.result());
            }
            case Reply.Told change -> {
                if (change.event() instanceof CoreEvent.RunsStarted started) {
                    // Only a start this client waits for: its token is its own.
                    several.replace(started.asked(), Optional.of(started));
                }
                told.accept(change.event());
            }
            case Reply.Call call -> called.accept(call);
            case Reply.Pilot pilot -> {
                Consumer<PilotState> watching = pilotWatcher;
                if (watching != null) watching.accept(pilot.state());
            }
        }
    }

    private void failWaiting() {
        waiting.values().forEach(asked -> asked.completeExceptionally(new IOException("The core stopped.")));
    }
}
