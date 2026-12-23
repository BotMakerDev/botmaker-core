// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.pilot.picker.PickerMessage.Closed;
import com.botmaker.core.pilot.picker.PickerMessage.Finger;
import com.botmaker.core.pilot.picker.PickerMessage.FromPhone;
import com.botmaker.core.pilot.picker.PickerMessage.Move;
import com.botmaker.core.pilot.picker.PickerMessage.Open;
import com.botmaker.core.pilot.picker.PickerMessage.Opened;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.Ping;
import com.botmaker.core.pilot.picker.PickerMessage.Pong;
import com.botmaker.core.pilot.picker.PickerMessage.Ready;
import com.botmaker.core.pilot.picker.PickerMessage.Refused;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.core.pilot.picker.PickerMessage.ToProgram;
import com.botmaker.core.run.JavaCommand;
import com.botmaker.core.run.variant.Variants;
import com.botmaker.shared.tools.UserDirs;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.ServiceLoader;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The programs that draw parameters for phones, one per phone and {@link #MOST} on this PC: each is a JVM of some
 * hundreds of MB. A program is bound to one bot and draws one parameter after another; the phone's opening of another
 * bot's ends it. One that hangs or stops is ended and said, never waited for.
 */
public final class Pickers implements AutoCloseable {

    /** How many are open at once. */
    static final int MOST = 2;

    static final String TOO_MANY = "Two pickers are already open on this computer.";
    static final String STOPPED = "The picker stopped on the computer.";
    static final String STUCK = "The picker stopped answering on the computer.";
    static final String NOT_STARTED = "The picker did not start on the computer.";

    /** From the phone's asking to the bot being bound: some 5 s on a warm PC. */
    static final long START_MILLIS = 60_000;
    /** How long the thread that draws may say nothing. */
    static final long ANSWER_MILLIS = 10_000;
    /** How long a phone that dropped its line finds its program again. */
    static final long AWAY_MILLIS = 60_000;
    /** How long a program told to end has to save what was picked. */
    private static final long LEAVE_MILLIS = 5_000;
    private static final long TICK_MILLIS = 1_000;

    /** One parameter opened by a phone. */
    public interface Session {

        /** Carries it to the program; nothing once another parameter is open, or before this one can be drawn. */
        void send(FromPhone message);

        /**
         * The line it was opened over dropped: the finger is off the picture, and the program waits a while for the
         * phone. Nothing once the phone opened another, so a line found dead late does not take the new one's program.
         */
        void left();
    }

    /** One program, its fields read and written under this object's lock. */
    private static final class Running {
        private final Object phone;
        private final Path bot;
        private final long asked;
        /** What the program is sent, in order, off everyone's thread: one that hangs reads nothing. Empty ends it. */
        private final BlockingQueue<Optional<ToProgram>> out = new LinkedBlockingQueue<>();
        private final CountDownLatch gone = new CountDownLatch(1);
        private Open open;
        /** Who hears of the last row asked for. */
        private Consumer<ToPhone> told;
        /** Who hears of each row, by its {@link Open}: the one before may say its last pick was kept, or not. */
        private final Map<Integer, Consumer<ToPhone>> rows = new HashMap<>();
        private ServerSocket server;
        private Process process;
        private PickerLink link;
        private boolean ready;
        /** The last {@link Open} the program took up, and the last it showed a picture of. */
        private int opened;
        private int drawn;
        private boolean ended;
        private OptionalLong pinged = OptionalLong.empty();
        private OptionalLong away = OptionalLong.empty();

        private Running(Object phone, Path bot, long asked) {
            this.phone = phone;
            this.bot = bot;
            this.asked = asked;
        }

        private void send(ToProgram message) {
            out.add(Optional.of(message));
        }
    }

    private final Optional<PickerProgram> program;
    private final Variants.Libraries libraries;
    private final LongSupplier millis;
    private final Map<Object, Running> running = new HashMap<>();
    /** Told to end and not gone yet; the next one starts after them. */
    private final List<Running> leaving = new ArrayList<>();
    private final Optional<ScheduledExecutorService> timer;
    private boolean closed;

    /** This PC's: the program this process's classpath offers, and each bot's own jars as {@code libraries} says. */
    public Pickers(Variants.Libraries libraries) {
        this(ServiceLoader.load(PickerProgram.class).findFirst(), libraries,
                () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()),
                Optional.of(Executors.newSingleThreadScheduledExecutor(
                        task -> Thread.ofPlatform().daemon().name("pickers").unstarted(task))));
        timer.orElseThrow().scheduleWithFixedDelay(this::tick, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
    }

    /** One whose clock the caller moves, calling {@link #tick} itself. */
    Pickers(PickerProgram program, Variants.Libraries libraries, LongSupplier millis) {
        this(Optional.of(program), libraries, millis, Optional.empty());
    }

    private Pickers(Optional<PickerProgram> program, Variants.Libraries libraries, LongSupplier millis,
                    Optional<ScheduledExecutorService> timer) {
        this.program = program;
        this.libraries = libraries;
        this.millis = millis;
        this.timer = timer;
    }

    /** Whether this PC can draw a parameter for a phone at all. */
    public boolean offered() {
        return program.isPresent();
    }

    /**
     * Opens {@code parameter} of the bot in {@code bot} for {@code phone}, on the program it has for that bot or a new
     * one; answers at once.
     *
     * @param phone the same for one phone however often its line drops
     * @param told  what the phone is told, from another thread or, when refused at once, before this returns
     */
    public Session open(Object phone, Path bot, ParamKey parameter, Page page, Consumer<ToPhone> told) {
        Path folder = bot.toAbsolutePath().normalize();
        Running mine;
        int number;
        synchronized (this) {
            Running before = running.get(phone);
            boolean same = before != null && before.bot.equals(folder);
            if (!same && before != null) end(before, Optional.empty(), false);
            if (!same && running.size() >= MOST) {
                running.values().stream().filter(each -> each.away.isPresent())
                        .min(Comparator.comparingLong(each -> each.away.getAsLong()))
                        .ifPresent(left -> end(left, Optional.empty(), false));
            }
            boolean room = same || running.size() < MOST;
            if (program.isEmpty() || closed || !room) {
                mine = null;
                number = 0;
            } else {
                mine = same ? before : new Running(phone, folder, millis.getAsLong());
                number = same ? mine.open.number() + 1 : 1;
                mine.open = new Open(number, parameter, page);
                mine.told = told;
                mine.rows.put(number, told);
                mine.away = OptionalLong.empty();
                if (mine.ready) mine.send(mine.open);
                if (!same) {
                    running.put(phone, mine);
                    Thread.ofVirtual().name("picker-start").start(() -> start(mine));
                }
            }
        }
        if (mine == null) {
            refuse(told, program.isEmpty() || closed ? NOT_STARTED : TOO_MANY);
            return new Session() {
                @Override
                public void send(FromPhone message) {}

                @Override
                public void left() {}
            };
        }
        return new Session() {
            @Override
            public void send(FromPhone message) {
                synchronized (Pickers.this) {
                    if (there() && mine.ready) mine.send(message);
                }
            }

            @Override
            public void left() {
                synchronized (Pickers.this) {
                    if (!there()) return;
                    mine.away = OptionalLong.of(millis.getAsLong());
                    mine.told = message -> {};
                    mine.rows.clear();
                    if (mine.ready) mine.send(new Finger(Move.CANCEL, 0, 0));
                }
            }

            private boolean there() {
                return !mine.ended && mine.away.isEmpty() && mine.open.number() == number;
            }
        };
    }

    /** {@code phone} left the bot's page: its program saves what was picked and ends. */
    public synchronized void done(Object phone) {
        Running mine = running.get(phone);
        if (mine != null) end(mine, Optional.empty(), false);
    }

    /** Ends every program, waiting for each to save what was picked. */
    @Override
    public void close() {
        List<Running> all;
        synchronized (this) {
            closed = true;
            for (Running each : List.copyOf(running.values())) end(each, Optional.empty(), false);
            all = List.copyOf(leaving);
        }
        timer.ifPresent(ScheduledExecutorService::shutdownNow);
        all.forEach(Pickers::awaitGone);
    }

    /** Asks each program whether it still draws, and ends those that took too long. */
    void tick() {
        long now = millis.getAsLong();
        List<Runnable> ends = new ArrayList<>();
        synchronized (this) {
            for (Running each : List.copyOf(running.values())) {
                if (since(each.away, now) >= AWAY_MILLIS) {
                    // Under the lock: a phone back a moment later must find it ended, not be left with it.
                    end(each, Optional.empty(), false);
                } else if (!each.ready) {
                    if (now - each.asked >= START_MILLIS) ends.add(() -> end(each, Optional.of(NOT_STARTED), true));
                } else if (each.pinged.isEmpty()) {
                    each.pinged = OptionalLong.of(now);
                    each.send(new Ping());
                } else if (since(each.pinged, now) >= ANSWER_MILLIS) {
                    ends.add(() -> end(each, Optional.of(STUCK), true));
                }
            }
        }
        ends.forEach(Runnable::run);
    }

    private static long since(OptionalLong then, long now) {
        return then.isEmpty() ? -1 : now - then.getAsLong();
    }

    /** Resolves the bot's jars, starts its program and reads what it says until it ends. */
    private void start(Running mine) {
        List<String> jars;
        try {
            jars = libraries.jars(mine.bot);
        } catch (IOException e) {
            end(mine, Optional.of(e.getMessage() == null ? NOT_STARTED : e.getMessage()), true);
            return;
        } catch (RuntimeException e) {
            failed(mine, e);
            return;
        }
        List<Running> before;
        synchronized (this) {
            before = List.copyOf(leaving);
        }
        before.stream().filter(each -> each != mine).forEach(Pickers::awaitGone);
        PickerLink link;
        try {
            link = join(mine, jars);
        } catch (IOException | RuntimeException e) {
            // Its end closes the server, which is how the wait for it is cut: said already then.
            failed(mine, e);
            return;
        }
        try (link) {
            while (true) heard(mine, link.read());
        } catch (IOException over) {
            stopped(mine);
        }
    }

    /** It ended by itself, or closed its line. */
    private void stopped(Running mine) {
        end(mine, Optional.of(ready(mine) ? STOPPED : NOT_STARTED), false);
    }

    private void failed(Running mine, Exception e) {
        synchronized (this) {
            if (mine.ended) return;
        }
        System.err.println("A picker did not start: " + e);
        end(mine, Optional.of(NOT_STARTED), true);
    }

    private PickerLink join(Running mine, List<String> jars) throws IOException {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        try (ServerSocket server = PickerLink.listen()) {
            Process process;
            synchronized (this) {
                if (mine.ended) throw new IOException("Not wanted any more");
                mine.server = server;
                process = new ProcessBuilder(command(program.orElseThrow())).redirectErrorStream(true).start();
                mine.process = process;
            }
            Thread.ofPlatform().daemon().name("picker-output").start(() -> print(process));
            process.onExit().thenRun(() -> stopped(mine));
            new PickerStart(server.getLocalPort(), token, mine.bot.toString(), jars).write(process.getOutputStream());
            PickerLink link = PickerLink.accept(server, token);
            synchronized (this) {
                mine.link = link;
            }
            Thread.ofVirtual().name("picker-send").start(() -> carry(mine, link));
            return link;
        }
    }

    /** The program's command: where this process keeps the user's values is where it writes them. */
    static List<String> command(PickerProgram program) {
        List<String> options = new ArrayList<>(program.options());
        // Always said, never left to its own reading: a sandbox's variable moves its folders and not a core's.
        options.add("-D" + UserDirs.CONFIG_PROPERTY + "=" + UserDirs.config());
        options.add("-D" + UserDirs.CACHE_PROPERTY + "=" + UserDirs.cache());
        options.add("-D" + UserDirs.DATA_PROPERTY + "=" + UserDirs.data());
        return JavaCommand.of(options, program.mainClass(), List.of());
    }

    private static void print(Process process) {
        try (BufferedReader lines = process.inputReader()) {
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                System.out.println("[picker] " + line);
            }
        } catch (IOException ended) {
            // Killed while it printed.
        }
    }

    private static void carry(Running mine, PickerLink link) {
        try {
            for (Optional<ToProgram> next = mine.out.take(); next.isPresent(); next = mine.out.take()) {
                link.send(next.get());
            }
            link.finish();
        } catch (IOException broken) {
            // Its reader says so.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void heard(Running mine, PickerMessage message) {
        Consumer<ToPhone> told;
        synchronized (this) {
            if (mine.ended) return;
            switch (message) {
                case Ready ignored -> {
                    mine.ready = true;
                    mine.send(mine.open);
                }
                case Pong ignored -> mine.pinged = OptionalLong.empty();
                case Opened now -> {
                    mine.opened = now.number();
                    mine.rows.keySet().removeIf(number -> number < now.number());
                }
                case Picture ignored -> mine.drawn = mine.opened;
                default -> { }
            }
            told = mine.opened == 0 ? mine.told : mine.rows.getOrDefault(mine.opened, nobody -> {});
            // The row before still says whether its last pick was kept, and shows or closes nothing any more. One that
            // never showed was not picked in: its refusal is that it could not be drawn, which matters no more.
            boolean stale = mine.opened != mine.open.number();
            if (mine.ready && stale && (message instanceof Picture || message instanceof Closed
                    || message instanceof Refused && mine.drawn != mine.opened)) return;
            if (!mine.ready && !(message instanceof Refused)) return;
        }
        if (!(message instanceof ToPhone said)) return;
        // Before it is ready, a refusal is the bot's: it could not be bound.
        if (message instanceof Refused why && !ready(mine)) end(mine, Optional.of(why.why()), false);
        else tell(told, said);
    }

    private synchronized boolean ready(Running mine) {
        return mine.ready;
    }

    /**
     * Ends {@code mine}, telling its phone {@code why}. With none nothing is told, so the lock may be held.
     *
     * @param now without leaving it the time to save: it hangs, or never started
     */
    private void end(Running mine, Optional<String> why, boolean now) {
        Consumer<ToPhone> told;
        synchronized (this) {
            if (mine.ended) return;
            mine.ended = true;
            running.remove(mine.phone, mine);
            leaving.add(mine);
            told = mine.told;
            mine.out.add(Optional.empty());
            boolean wait = !now && mine.link != null;
            Thread.ofVirtual().name("picker-end").start(() -> letGo(mine, wait));
        }
        why.ifPresent(sentence -> refuse(told, sentence));
    }

    private void letGo(Running mine, boolean wait) {
        try {
            if (mine.server != null) mine.server.close();
            Process process = mine.process;
            if (process != null) {
                if (!wait || !process.waitFor(LEAVE_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                }
                process.waitFor();
            }
            if (mine.link != null) mine.link.close();
        } catch (IOException e) {
            System.err.println("A picker's socket did not close: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                leaving.remove(mine);
            }
            mine.gone.countDown();
        }
    }

    private static void awaitGone(Running mine) {
        try {
            mine.gone.await(2 * LEAVE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void refuse(Consumer<ToPhone> told, String why) {
        tell(told, new Refused(why));
        tell(told, new Closed());
    }

    /** One phone that cannot be told never stops the others' programs from being looked after. */
    private static void tell(Consumer<ToPhone> told, ToPhone message) {
        try {
            told.accept(message);
        } catch (RuntimeException e) {
            System.err.println("A phone was not told what its picker says: " + e);
        }
    }
}
