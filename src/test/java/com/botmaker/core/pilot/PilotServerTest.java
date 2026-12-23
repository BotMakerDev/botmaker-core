// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.picker.PickerMessage.Back;
import com.botmaker.core.pilot.picker.PickerMessage.FromPhone;
import com.botmaker.core.pilot.picker.PickerMessage.Next;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.core.pilot.picker.Pickers;
import com.botmaker.core.runview.PilotFakes;
import com.botmaker.core.runview.RunViewsTest;
import com.botmaker.core.runview.RunRoutes;
import com.botmaker.core.runview.RunRoute;
import com.botmaker.core.runview.TargetCapture;
import com.botmaker.core.runview.RunViews;
import com.botmaker.plugin.api.Runs;
import com.botmaker.plugin.api.StudioPlugin;
import com.botmaker.plugin.api.TraceLine;
import com.botmaker.shared.capture.NativeControllerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capture-free test of {@link PilotServer}: it boots, serves the web app it finds on the classpath, and its
 * WebSocket is token-gated. The plugin view used here names nothing to show, so an authorized phone is connected
 * without any screen being captured.
 */
class PilotServerTest {

    /** The host's run, as a test drives it: it keeps the listeners and counts the starts. */
    private static final class HeldRuns implements Runs {
        final List<Consumer<Boolean>> state = new ArrayList<>();
        final List<Consumer<byte[]>> telemetry = new ArrayList<>();
        final List<Consumer<TraceLine>> trace = new ArrayList<>();
        final CountDownLatch started = new CountDownLatch(1);

        @Override public void start() { started.countDown(); }
        @Override public void stop() { }
        @Override public boolean isRunning() { return false; }
        @Override public OptionalLong pid() { return OptionalLong.empty(); }
        @Override public AutoCloseable onStateChanged(Consumer<Boolean> l) { state.add(l); return () -> { }; }
        @Override public AutoCloseable onTelemetry(Consumer<byte[]> l) { telemetry.add(l); return () -> { }; }
        @Override public AutoCloseable onTrace(Consumer<TraceLine> l) { trace.add(l); return () -> { }; }
    }

    private final HeldRuns runs = new HeldRuns();
    private PilotServer server;

    @BeforeEach
    void noRealInput() {
        NativeControllerFactory.setForTesting(new PilotFakes.RecordingController());
        RunViewsTest.Shows.open = false;
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        NativeControllerFactory.setForTesting(null);
        RunViewsTest.Shows.open = true;
    }

    private PilotServer.Endpoint start() {
        return start(PilotRuns.NONE);
    }

    private PilotServer.Endpoint start(PilotRuns listing) {
        return start(listing, PilotBots.NONE);
    }

    private PilotServer.Endpoint start(PilotRuns listing, PilotBots bots) {
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> bound, null, Runnable::run, () -> { });
        server = new PilotServer(runs, views, new RunRoutes(() -> null, views::shown, serial -> null),
                new TargetCapture(null), new PilotControlService(runs), PairingStore.inMemory(), listing, bots);
        return server.start("127.0.0.1");
    }

    /** One bot, {@code farmer}, with no parameter; setting {@code bad} is refused and starting it once works. */
    private static final class OneBot implements PilotBots {
        private final List<String> asked = new CopyOnWriteArrayList<>();

        @Override public List<Bot> bots() { return List.of(new Bot("farmer", "Farmer")); }

        @Override public List<PhoneParameter> params(String bot) {
            if (!bot.equals("farmer")) throw new IllegalArgumentException(GONE);
            return List.of();
        }

        @Override public List<PhoneParameter> set(String bot, String param, Optional<String> typed) {
            asked.add(param + "=" + typed.orElse("(default)"));
            if (param.equals("bad")) throw new IllegalArgumentException("Not a value.");
            return List.of();
        }

        @Override public String start(String bot) {
            asked.add("start");
            if (asked.stream().filter("start"::equals).count() > 1) throw new IllegalStateException("broken");
            return "run-1";
        }
    }

    @Test
    void aPhoneSetsUpAndStartsABotOfThisPc() throws Exception {
        OneBot bots = new OneBot();
        PilotServer.Endpoint ep = start(PilotRuns.NONE, bots);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        assertTrue(next(heard, "bots").contains("Farmer"), "told as it connects");

        ws.sendText("{\"cmd\":\"params\",\"bot\":\"farmer\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(next(heard, "params").contains("\"params\":[]"));
        ws.sendText("{\"cmd\":\"params\",\"bot\":\"/etc\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(next(heard, "params").contains(PilotBots.GONE));

        ws.sendText("{\"cmd\":\"set\",\"bot\":\"farmer\",\"param\":\"good\",\"value\":\"5\"}", true)
                .get(5, TimeUnit.SECONDS);
        assertTrue(next(heard, "params").contains("\"refused\":null"));
        ws.sendText("{\"cmd\":\"set\",\"bot\":\"farmer\",\"param\":\"good\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "params");
        ws.sendText("{\"cmd\":\"set\",\"bot\":\"farmer\",\"param\":\"bad\",\"value\":\"x\"}", true)
                .get(5, TimeUnit.SECONDS);
        String refused = next(heard, "params");
        assertTrue(refused.contains("Not a value.") && refused.contains("\"params\":null"), refused);

        ws.sendText("{\"cmd\":\"start-bot\",\"bot\":\"farmer\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(next(heard, "started").contains("\"runId\":\"run-1\""));
        ws.sendText("{\"cmd\":\"start-bot\",\"bot\":\"farmer\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(next(heard, "started").contains("\"runId\":null"), "a failure is said, not lost");
        assertEquals(List.of("good=5", "good=(default)", "bad=x", "start", "start"), bots.asked);
    }

    @Test
    void aStartThatTakesLongHoldsBackNoOtherAnswer() throws Exception {
        CountDownLatch compiled = new CountDownLatch(1);
        PilotServer.Endpoint ep = start(PilotRuns.NONE, new PilotBots() {
            @Override public List<Bot> bots() { return List.of(new Bot("farmer", "Farmer")); }
            @Override public List<PhoneParameter> params(String bot) { return List.of(); }
            @Override public List<PhoneParameter> set(String bot, String param, Optional<String> typed) {
                return List.of();
            }
            @Override public String start(String bot) {
                try {
                    compiled.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "run-1";
            }
        });
        try {
            BlockingQueue<String> heard = new LinkedBlockingQueue<>();
            WebSocket ws = connect(ep, heard);
            ws.sendText("{\"cmd\":\"start-bot\",\"bot\":\"farmer\"}", true).get(5, TimeUnit.SECONDS);
            ws.sendText("{\"cmd\":\"params\",\"bot\":\"farmer\"}", true).get(5, TimeUnit.SECONDS);
            next(heard, "params");
            compiled.countDown();
            next(heard, "started", "run-1");
        } finally {
            compiled.countDown();
        }
    }

    /** Shows {@code picture} of whatever is opened, and keeps what the phone did and who left. */
    private static final class Drawing implements PilotBots {
        private static final byte[] FACTS = "{\"picture\":7}".getBytes(StandardCharsets.UTF_8);
        private final BlockingQueue<Object> did = new LinkedBlockingQueue<>();

        @Override public List<Bot> bots() { return List.of(new Bot("farmer", "Farmer")); }
        @Override public List<PhoneParameter> params(String bot) { return List.of(); }
        @Override public List<PhoneParameter> set(String bot, String param, Optional<String> typed) {
            return List.of();
        }
        @Override public String start(String bot) { return "run-1"; }

        @Override public Pickers.Session openPicker(Object phone, String bot, String param, Page page,
                                                    Consumer<ToPhone> told) {
            if (!bot.equals("farmer")) throw new IllegalArgumentException(GONE);
            told.accept(new Picture(FACTS, new byte[] {1, 2}));
            return new Pickers.Session() {
                @Override public void send(FromPhone message) { did.add(message); }
                @Override public void left() { did.add("left"); }
            };
        }

        @Override public void pickerDone(Object phone) { did.add("done " + phone); }

        private Object next() throws InterruptedException {
            return did.poll(5, TimeUnit.SECONDS);
        }
    }

    private static final String OPEN = "{\"cmd\":\"open-picker\",\"bot\":\"farmer\",\"param\":\"ROUTE\",\"width\":360,"
            + "\"height\":640,\"scale\":2,\"dark\":true,\"phone\":\"p1\"}";

    @Test
    void aParametersPictureGoesToThePhoneThatOpenedItAlone() throws Exception {
        Drawing bots = new Drawing();
        PilotServer.Endpoint ep = start(PilotRuns.NONE, bots);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        BlockingQueue<byte[]> pictures = new LinkedBlockingQueue<>();
        BlockingQueue<String> other = new LinkedBlockingQueue<>();
        BlockingQueue<byte[]> others = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard, pictures);
        WebSocket watching = connect(ep, other, others);
        next(other, "bots");

        ws.sendText("{\"cmd\":\"finger\",\"do\":\"down\",\"x\":1,\"y\":2}", true).get(5, TimeUnit.SECONDS);
        ws.sendText(OPEN, true).get(5, TimeUnit.SECONDS);
        assertContains("\"state\":\"opening\"", next(heard, "picker"));
        assertContains("\"state\":\"open\"", next(heard, "picker"));
        byte[] picture = pictures.poll(5, TimeUnit.SECONDS);
        assertNotNull(picture);
        assertEquals(PhonePicker.BINARY_PICKER, picture[0]);
        assertEquals(1 + 4 + Drawing.FACTS.length + 2, picture.length);

        ws.sendText("{\"cmd\":\"seen-picture\",\"picture\":7}", true).get(5, TimeUnit.SECONDS);
        assertEquals(new Next(), bots.next(), "the finger before anything was open did nothing");
        ws.abort();
        assertEquals("left", bots.next(), "a dropped line keeps what draws a while");
        assertTrue(others.isEmpty());
        assertTrue(other.stream().noneMatch(message -> message.contains("\"picker\"")), other.toString());
        watching.abort();
    }

    @Test
    void anUnlistedBotIsRefusedAndARevokedPhoneEndsItsPicker() throws Exception {
        Drawing bots = new Drawing();
        PilotServer.Endpoint ep = start(PilotRuns.NONE, bots);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard, new LinkedBlockingQueue<>());
        ws.sendText(OPEN.replace("farmer", "/etc"), true).get(5, TimeUnit.SECONDS);
        assertContains(PilotBots.GONE, next(heard, "picker", "ended"));

        ws.sendText(OPEN, true).get(5, TimeUnit.SECONDS);
        next(heard, "picker", "\"open\"");
        // Its opening answers a moment after its picture: a command that runs after it says it has.
        ws.sendText("{\"cmd\":\"picker-back\"}", true).get(5, TimeUnit.SECONDS);
        assertEquals(new Back(), bots.next());
        server.resetToken();
        assertEquals("done p1", bots.next());
    }

    @Test
    void aPhoneShownARunsPictureTellsAParametersFromItByItsMarker() throws Exception {
        PilotServer.Endpoint ep = startWithPicturedSideRun(new AtomicInteger(), new Drawing());
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        BlockingQueue<byte[]> pictures = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard, pictures);
        next(heard, "runs", "run-s");
        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-s\"}", true).get(5, TimeUnit.SECONDS);
        assertNotNull(pictures.poll(5, TimeUnit.SECONDS));
        ws.sendText(OPEN, true).get(5, TimeUnit.SECONDS);
        next(heard, "picker", "\"open\"");
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        byte[] picture = pictures.poll(5, TimeUnit.SECONDS);
        // A run's starts by where it is on the screen, four numbers of four bytes.
        while (picture != null && picture[0] == 0 && System.nanoTime() < until) {
            picture = pictures.poll(5, TimeUnit.SECONDS);
        }
        assertNotNull(picture);
        assertEquals(PhonePicker.BINARY_PICKER, picture[0]);
        ws.abort();
    }

    @Test
    void aHostThatOffersNoBotsNeverSpeaksOfThem() throws Exception {
        PilotServer.Endpoint ep = start();
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        ws.sendText("{\"cmd\":\"bots\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "ping");
        assertTrue(heard.stream().noneMatch(message -> message.contains("\"type\":\"bots\"")));
    }

    /** Two live runs, the first of which the open project holds. */
    private static PilotRuns listed(String viewed, String... ids) {
        List<PilotRuns.Listed> live = new ArrayList<>();
        for (String id : ids) live.add(new PilotRuns.Listed(id, "Bot " + id, 1_000L * (live.size() + 1)));
        return new PilotRuns() {
            @Override public List<Listed> live() { return live; }
            @Override public Optional<String> viewed() { return Optional.ofNullable(viewed); }
        };
    }

    private static WebSocket connect(PilotServer.Endpoint ep, BlockingQueue<String> heard) throws Exception {
        return connect(ep, heard, new LinkedBlockingQueue<>());
    }

    private static WebSocket connect(PilotServer.Endpoint ep, BlockingQueue<String> heard,
                                     BlockingQueue<byte[]> pictures) throws Exception {
        return HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://127.0.0.1:" + ep.port() + "/ws?token=" + ep.token()),
                        new WebSocket.Listener() {
                            private final StringBuilder part = new StringBuilder();
                            private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

                            @Override public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
                                byte[] some = new byte[data.remaining()];
                                data.get(some);
                                bytes.writeBytes(some);
                                if (last) {
                                    pictures.add(bytes.toByteArray());
                                    bytes.reset();
                                }
                                w.request(1);
                                return null;
                            }

                            @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                                part.append(data);
                                if (last) {
                                    heard.add(part.toString());
                                    part.setLength(0);
                                }
                                w.request(1);
                                return null;
                            }
                        })
                .get(5, TimeUnit.SECONDS);
    }

    /** The next message of {@code type}, skipping the others. */
    private static String next(BlockingQueue<String> heard, String type) throws InterruptedException {
        return next(heard, type, "");
    }

    /**
     * The next message of {@code type} that holds {@code part}: a list or a state may be told twice while a phone
     * connects, and a test waits for the one it is about.
     */
    private static String next(BlockingQueue<String> heard, String type, String part) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            String message = heard.poll(1, TimeUnit.SECONDS);
            if (message != null && message.contains("\"type\":\"" + type + "\"") && message.contains(part)) {
                return message;
            }
        }
        throw new AssertionError("no " + type + " with " + part + " heard");
    }

    private static TraceLine line(int number) {
        return new TraceLine(Instant.EPOCH, TraceLine.Level.INFO, "Bot", "line " + number, 1, "", "", "",
                OptionalInt.empty(), Optional.empty());
    }

    @Test
    void servesStaticUiAndGatesWebSocketByToken() throws Exception {
        PilotServer.Endpoint ep = start();
        HttpClient http = HttpClient.newHttpClient();

        HttpResponse<String> page = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ep.port() + "/")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("BotPilot"), "served page should be the pilot UI");

        // A bad token must be rejected: the server closes the session right after connect.
        CountDownLatch closed = new CountDownLatch(1);
        AtomicInteger closeCode = new AtomicInteger();
        WebSocket ws = http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://127.0.0.1:" + ep.port() + "/ws?token=WRONG"),
                        new WebSocket.Listener() {
                            @Override public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                                closeCode.set(code);
                                closed.countDown();
                                return null;
                            }
                            @Override public void onError(WebSocket w, Throwable error) {
                                closed.countDown();
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        assertTrue(closed.await(5, TimeUnit.SECONDS), "unauthorized WS should be closed by the server");
        assertEquals(PilotServer.BAD_TOKEN, closeCode.get(), "the phone must be able to tell it from a lost link");
        ws.abort();
    }

    @Test
    void aPairedPhoneHearsTheRunAndStartsIt() throws Exception {
        PilotServer.Endpoint ep = start();
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://127.0.0.1:" + ep.port() + "/ws?token=" + ep.token()),
                        new WebSocket.Listener() {
                            private final StringBuilder part = new StringBuilder();

                            @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                                part.append(data);
                                if (last) {
                                    heard.add(part.toString());
                                    part.setLength(0);
                                }
                                w.request(1);
                                return null;
                            }
                        })
                .get(5, TimeUnit.SECONDS);

        assertContains("\"type\":\"input\"", heard.poll(5, TimeUnit.SECONDS));
        assertContains("\"type\":\"runs\"", heard.poll(5, TimeUnit.SECONDS));
        String state = heard.poll(5, TimeUnit.SECONDS);
        assertContains("\"type\":\"state\"", state);
        assertFalse(state.contains("runId"), "no run is listed, so the message is what the released app was sent");

        runs.telemetry.forEach(l -> l.accept("{\"type\":\"telemetry\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals("{\"type\":\"telemetry\"}", heard.poll(5, TimeUnit.SECONDS), "the view writes the overlay");

        ws.sendText("{\"cmd\":\"start\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(runs.started.await(5, TimeUnit.SECONDS));
        ws.abort();
    }

    @Test
    void aPhoneIsShownTheRunTheProjectHoldsAndMayPickAnotherThatHasNoViewAndNoControl() throws Exception {
        PilotServer.Endpoint ep = start(listed("run-b", "run-a", "run-b"));
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);

        assertContains("\"id\":\"run-a\"", next(heard, "runs", "\"selected\":\"run-b\""));
        next(heard, "state", "\"runId\":\"run-b\"");

        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-a\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "runs", "\"selected\":\"run-a\"");
        String noView = next(heard, "state", "no view");
        assertContains("no view of this run yet", noView);
        assertContains("\"runId\":\"run-a\"", noView);

        // Its commands are refused, and so are its gestures: nothing of it is driven.
        ws.sendText("{\"cmd\":\"interact\",\"on\":true}", true).get(5, TimeUnit.SECONDS);
        ws.sendText("{\"cmd\":\"start\"}", true).get(5, TimeUnit.SECONDS);
        // One notice each: the second, left unread, could land after the clear below (CI, 2026-12-15).
        assertContains("cannot be controlled", next(heard, "notice"));
        assertContains("cannot be controlled", next(heard, "notice"));
        assertEquals(1, runs.started.getCount());
        assertEquals(List.of(), server.connected().stream().filter(PilotServer.Connected::interact).toList());

        // Disarming is never refused: the first notice heard after it is the next command's.
        heard.clear();
        ws.sendText("{\"cmd\":\"interact\",\"on\":false}", true).get(5, TimeUnit.SECONDS);
        ws.sendText("{\"cmd\":\"select\",\"run\":\"gone\"}", true).get(5, TimeUnit.SECONDS);
        assertContains("not running any more", next(heard, "notice"));

        // A command names its run, and the one shown by the other phone's pick is not this one's.
        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-b\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "runs", "\"selected\":\"run-b\"");
        ws.sendText("{\"cmd\":\"start\",\"run\":\"run-a\"}", true).get(5, TimeUnit.SECONDS);
        assertContains("cannot be controlled", next(heard, "notice"));
        assertEquals(1, runs.started.getCount());
        ws.sendText("{\"cmd\":\"start\",\"run\":\"run-b\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(runs.started.await(5, TimeUnit.SECONDS));
        ws.abort();
    }

    @Test
    void aRunThatIsNotListedCannotBePicked() throws Exception {
        PilotServer.Endpoint ep = start(listed("run-a", "run-a"));
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        next(heard, "state");

        ws.sendText("{\"cmd\":\"select\",\"run\":\"gone\"}", true).get(5, TimeUnit.SECONDS);
        assertContains("not running any more", next(heard, "notice"));
        next(heard, "runs", "\"selected\":\"run-a\"");
        ws.abort();
    }

    @Test
    void anOtherProcessRunIsShownWithNoViewButTheOpenProjectsBotCanStillStart() throws Exception {
        PilotServer.Endpoint ep = start(listed(null, "run-x"));
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);

        // A phone that picked nothing keeps the open project's idle views, as the released app always had.
        String list = next(heard, "runs", "run-x");
        assertFalse(list.contains("\"selected\":\"run-x\""), list);
        assertFalse(next(heard, "state").contains("no view"));

        // Picking the run shows its missing view.
        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-x\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "runs", "\"selected\":\"run-x\"");
        next(heard, "state", "no view of this run yet");

        // Starting names no run and starts the project's own bot, which no run holds.
        ws.sendText("{\"cmd\":\"start\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(runs.started.await(5, TimeUnit.SECONDS));
        ws.abort();
    }

    /** A run this core started beside the bot has views of its own: its phone is told that run's state, not "no view". */
    @Test
    void aSideRunsPhoneIsServedByTheRunsOwnStage() throws Exception {
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews sideViews = new RunViews(() -> bound, null, Runnable::run, () -> { });
        PilotRuns listing = new PilotRuns() {
            @Override public List<Listed> live() { return List.of(new Listed("run-s", "Sign in", 1_000L)); }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public Optional<RunViews> viewsOf(String id) {
                return "run-s".equals(id) ? Optional.of(sideViews) : Optional.empty();
            }
        };
        PilotServer.Endpoint ep = start(listing);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        next(heard, "runs", "run-s");

        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-s\"}", true).get(5, TimeUnit.SECONDS);
        // The stage's own frame loop finds nothing to show and says why, which "no view of this run yet" never would.
        String state = next(heard, "state", "The game window is closed.");
        assertContains("\"runId\":\"run-s\"", state);
        ws.abort();
    }

    /** A listing of one side run, "run-s" of the instance "Pixel 5", with the views its stage is built from. */
    private PilotServer.Endpoint startWithPicturedSideRun(AtomicInteger grabs) {
        return startWithPicturedSideRun(grabs, PilotBots.NONE);
    }

    private PilotServer.Endpoint startWithPicturedSideRun(AtomicInteger grabs, PilotBots bots) {
        List<StudioPlugin> bound = List.of(new RunViewsTest.Plugin());
        RunViews sideViews = new RunViews(() -> bound, null, Runnable::run, () -> { });
        PilotRuns listing = new PilotRuns() {
            @Override public List<Listed> live() {
                return List.of(new Listed("run-s", "Sign in", "Pixel 5", 1_000L));
            }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public Optional<RunViews> viewsOf(String id) {
                return "run-s".equals(id) ? Optional.of(sideViews) : Optional.empty();
            }
        };
        TargetCapture picture = new TargetCapture(null) {
            @Override public Resolved resolve(RunRoute route) {
                grabs.incrementAndGet();
                return new Resolved(route, new Capture(new java.awt.image.BufferedImage(320, 200,
                        java.awt.image.BufferedImage.TYPE_INT_RGB), 0, 0, 320, 200));
            }
        };
        List<StudioPlugin> idleBound = List.of(new RunViewsTest.Plugin());
        RunViews views = new RunViews(() -> idleBound, null, Runnable::run, () -> { });
        server = new PilotServer(runs, views, new RunRoutes(() -> null, views::shown, serial -> null),
                new TargetCapture(null), new PilotControlService(runs), PairingStore.inMemory(), listing, bots,
                (run, shown) -> new PilotStage(run, shown, RunRoutes.sideOf(shown), picture,
                        new PilotVideo(160, 24)));
        return server.start("127.0.0.1");
    }

    @Test
    void theRunsListNamesTheInstanceOfEachRun() throws Exception {
        PilotServer.Endpoint ep = startWithPicturedSideRun(new AtomicInteger());
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        assertContains("\"instance\":\"Pixel 5\"", next(heard, "runs", "run-s"));
        ws.abort();
    }

    @Test
    void aPhoneWithItsOverviewOpenIsSentAThumbnailOfARunNoPhoneIsShown() throws Exception {
        AtomicInteger grabs = new AtomicInteger();
        PilotServer.Endpoint ep = startWithPicturedSideRun(grabs);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        next(heard, "runs", "run-s");

        ws.sendText("{\"cmd\":\"overview\",\"on\":true}", true).get(5, TimeUnit.SECONDS);
        String thumb = next(heard, "thumb", "run-s");
        assertContains("\"jpeg\":\"/9j/", thumb);   // a JPEG, base64
        assertTrue(grabs.get() > 0);
        ws.abort();
    }

    @Test
    void aPhoneThatNeverOpenedItsOverviewIsSentNoThumbnailAndNothingIsGrabbed() throws Exception {
        AtomicInteger grabs = new AtomicInteger();
        PilotServer.Endpoint ep = startWithPicturedSideRun(grabs);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        next(heard, "runs", "run-s");

        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2500);
        while (System.nanoTime() < until) {
            String message = heard.poll(200, TimeUnit.MILLISECONDS);
            assertTrue(message == null || !message.contains("\"type\":\"thumb\""), message);
        }
        assertEquals(0, grabs.get());
        ws.abort();
    }

    /** A phone on another page of the app stays connected, and nothing is grabbed for it until it looks again. */
    @Test
    void aPhoneOnAnotherPageIsGrabbedNoPicture() throws Exception {
        AtomicInteger grabs = new AtomicInteger();
        PilotServer.Endpoint ep = startWithPicturedSideRun(grabs);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        next(heard, "runs", "run-s");
        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-s\"}", true).get(5, TimeUnit.SECONDS);
        assertTrue(growsFrom(grabs, 0), "a phone shown the run is sent its picture");

        ws.sendText("{\"cmd\":\"watch\",\"on\":false}", true).get(5, TimeUnit.SECONDS);
        Thread.sleep(500);   // the command and a grab already going
        int before = grabs.get();
        Thread.sleep(700);
        assertEquals(before, grabs.get());

        ws.sendText("{\"cmd\":\"watch\",\"on\":true}", true).get(5, TimeUnit.SECONDS);
        assertTrue(growsFrom(grabs, before), "its picture comes back");
        ws.abort();
    }

    private static boolean growsFrom(AtomicInteger count, int from) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (count.get() <= from && System.nanoTime() < until) Thread.sleep(20);
        return count.get() > from;
    }

    /** A run the pilot holds no view for is stopped, paused and resumed by its id, and only while the phone is shown it. */
    @Test
    void aRunWithNoViewCanBePausedResumedAndStoppedByItsId() throws Exception {
        List<String> signalled = new ArrayList<>();
        java.util.Set<String> paused = java.util.concurrent.ConcurrentHashMap.newKeySet();
        PilotRuns listing = new PilotRuns() {
            @Override public List<Listed> live() { return List.of(new Listed("run-x", "Bot x", 1_000L)); }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public java.util.Set<String> paused() { return paused; }
            @Override public Optional<String> pause(String id) { signalled.add("pause " + id); paused.add(id); return Optional.empty(); }
            @Override public Optional<String> resume(String id) { signalled.add("resume " + id); paused.remove(id); return Optional.empty(); }
            @Override public Optional<String> stop(String id) { signalled.add("stop " + id); return Optional.of("denied"); }
        };
        PilotServer.Endpoint ep = start(listing);
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        WebSocket ws = connect(ep, heard);
        next(heard, "runs", "run-x");

        // A phone shown no run (the idle views) cannot signal a run it is not shown.
        ws.sendText("{\"cmd\":\"pause\",\"run\":\"run-x\"}", true).get(5, TimeUnit.SECONDS);
        assertContains("no view", next(heard, "notice"));
        assertEquals(List.of(), signalled);

        ws.sendText("{\"cmd\":\"select\",\"run\":\"run-x\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "runs", "\"selected\":\"run-x\"");
        ws.sendText("{\"cmd\":\"pause\",\"run\":\"run-x\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "runs", "\"state\":\"paused\"");
        ws.sendText("{\"cmd\":\"resume\"}", true).get(5, TimeUnit.SECONDS);
        next(heard, "runs", "\"state\":\"running\"");
        ws.sendText("{\"cmd\":\"stop\",\"run\":\"run-x\"}", true).get(5, TimeUnit.SECONDS);
        assertContains("denied", next(heard, "notice"));
        assertEquals(List.of("pause run-x", "resume run-x", "stop run-x"), signalled);
        ws.abort();
    }

    private static void assertContains(String part, String message) {
        assertNotNull(message, "nothing heard, waiting for " + part);
        assertTrue(message.contains(part), message);
    }

    /** A tunnel that came up for a server closed meanwhile has nothing else to close it. */
    @Test
    void aFrontAttachedAfterTheServerClosedIsClosedAtOnce() {
        start();
        server.close();

        AtomicBoolean frontClosed = new AtomicBoolean();
        assertFalse(server.attach(() -> frontClosed.set(true)));
        assertTrue(frontClosed.get());
    }

    /**
     * The log drawer's backlog: the run's last lines, kept for a phone that connects mid-run, and emptied when
     * the next run starts. Driven through the host's listeners, with no phone connected (so nothing captures).
     */
    @Test
    void keepsTheRunsLastTraceLinesForTheNextPhoneAndForgetsThemWhenARunStarts() {
        start();

        for (int i = 0; i < PilotServer.TRACE_BACKLOG + 5; i++) {
            TraceLine line = line(i);
            runs.trace.forEach(l -> l.accept(line));
        }

        List<String> kept = server.traceBacklog();
        assertEquals(PilotServer.TRACE_BACKLOG, kept.size());
        assertTrue(kept.getFirst().contains("\"line 5\""), kept.getFirst());
        assertTrue(kept.getLast().contains("\"line " + (PilotServer.TRACE_BACKLOG + 4) + "\""));

        runs.state.forEach(l -> l.accept(true));
        assertEquals(List.of(), server.traceBacklog(), "a new run starts the drawer empty");
    }

    /** A status-only phone (the account home's refresh): what it heard, and when the server closed it. */
    private record StatusOnly(WebSocket socket, BlockingQueue<String> heard, CountDownLatch closed, AtomicInteger code) {}

    private static StatusOnly connectStatusOnly(PilotServer.Endpoint ep) throws Exception {
        BlockingQueue<String> heard = new LinkedBlockingQueue<>();
        CountDownLatch closed = new CountDownLatch(1);
        AtomicInteger code = new AtomicInteger();
        WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://127.0.0.1:" + ep.port() + "/ws?token=" + ep.token() + "&statusOnly=1"),
                        new WebSocket.Listener() {
                            private final StringBuilder part = new StringBuilder();

                            @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                                part.append(data);
                                if (last) {
                                    heard.add(part.toString());
                                    part.setLength(0);
                                }
                                w.request(1);
                                return null;
                            }

                            @Override public CompletionStage<?> onClose(WebSocket w, int status, String reason) {
                                code.set(status);
                                closed.countDown();
                                return null;
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        return new StatusOnly(socket, heard, closed, code);
    }

    @Test
    void statusOnlyClosesWithinFiveSeconds() throws Exception {
        PilotServer.Endpoint ep = start(listed("a", "a", "b"));

        StatusOnly phone = connectStatusOnly(ep);

        String runsMessage = next(phone.heard(), "runs");
        assertTrue(runsMessage.contains("\"a\"") && runsMessage.contains("\"b\""), runsMessage);
        assertTrue(phone.closed().await(5, TimeUnit.SECONDS), "the server closes a status-only phone itself");
        assertEquals(1000, phone.code().get());
        assertTrue(server.connected().isEmpty(), "a status-only phone is never a connected phone");
    }

    @Test
    void statusOnlyClientDoesNotHoldBackWake() throws Exception {
        java.util.concurrent.atomic.AtomicReference<List<com.botmaker.core.event.CoreEvent.InputAsked>> asks =
                new java.util.concurrent.atomic.AtomicReference<>(List.of());
        PilotServer.Endpoint ep = start(new PilotRuns() {
            @Override public List<Listed> live() { return List.of(); }
            @Override public Optional<String> viewed() { return Optional.empty(); }
            @Override public List<com.botmaker.core.event.CoreEvent.InputAsked> asks() { return asks.get(); }
        });
        PilotWakeTest.CountingTransport transport =
                new PilotWakeTest.CountingTransport(com.botmaker.core.pilot.transport.TransportKind.RELAY);
        server.attach(transport);
        // A client that, unlike a phone, never closes: only the server's own close ends it.
        AtomicBoolean seen = new AtomicBoolean();
        server.onPhonesChanged(() -> seen.set(true));

        StatusOnly phone = connectStatusOnly(ep);
        next(phone.heard(), "runs");
        asks.set(List.of(new com.botmaker.core.event.CoreEvent.InputAsked(1, "text", "Code?", List.of(), 0, "", "", null)));

        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (transport.wakes.get() == 0 && System.nanoTime() < end) Thread.sleep(10);
        assertEquals(1, transport.wakes.get(), "a status-only phone is not watching: the ask wakes the phones");
        assertFalse(seen.get(), "a status-only phone never shows as a connected phone");
    }
}
