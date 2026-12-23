// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.pilot.picker.PickerMessage.Back;
import com.botmaker.core.pilot.picker.PickerMessage.Closed;
import com.botmaker.core.pilot.picker.PickerMessage.Finger;
import com.botmaker.core.pilot.picker.PickerMessage.Hello;
import com.botmaker.core.pilot.picker.PickerMessage.Leave;
import com.botmaker.core.pilot.picker.PickerMessage.Move;
import com.botmaker.core.pilot.picker.PickerMessage.Next;
import com.botmaker.core.pilot.picker.PickerMessage.Open;
import com.botmaker.core.pilot.picker.PickerMessage.Opened;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.Ping;
import com.botmaker.core.pilot.picker.PickerMessage.Pong;
import com.botmaker.core.pilot.picker.PickerMessage.Ready;
import com.botmaker.core.pilot.picker.PickerMessage.Refused;
import com.botmaker.core.pilot.picker.PickerMessage.Said;
import com.botmaker.core.pilot.picker.PickerMessage.Saved;
import com.botmaker.core.pilot.picker.PickerMessage.Typed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(30)
class PickerLinkTest {

    private static final String TOKEN = "0123456789abcdef";
    private ServerSocket server;
    private CompletableFuture<PickerLink> core;

    @BeforeEach
    void listen() throws IOException {
        server = PickerLink.listen();
        core = CompletableFuture.supplyAsync(() -> {
            try {
                return PickerLink.accept(server, TOKEN);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, Thread::startVirtualThread);   // not the common pool: accept's own timeouts run there
    }

    @AfterEach
    void close() throws IOException {
        server.close();
    }

    private PickerLink program() throws IOException {
        return PickerLink.join(new PickerStart(server.getLocalPort(), TOKEN, "/bot", List.of()));
    }

    /** One who joined; a read on it fails in time, as no interrupt ends one. */
    private Socket stranger() throws IOException {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
        socket.setSoTimeout(5_000);
        return socket;
    }

    @Test
    void aLargePictureCrossesWhole() throws IOException {
        byte[] jpeg = new byte[300_000];
        new Random(7).nextBytes(jpeg);
        byte[] facts = "{\"title\":\"Choisis où l'été commence — 日本\"}".getBytes(StandardCharsets.UTF_8);
        try (PickerLink program = program(); PickerLink here = core.join()) {
            program.send(new Picture(facts, jpeg));
            program.send(new Picture(facts, new byte[0]));
            Picture whole = assertInstanceOf(Picture.class, here.read());
            assertArrayEquals(facts, whole.facts());
            assertArrayEquals(jpeg, whole.jpeg());
            Picture hidden = assertInstanceOf(Picture.class, here.read());
            assertArrayEquals(facts, hidden.facts());
            assertEquals(0, hidden.jpeg().length);
        }
    }

    /** Every message, in order, both ways: a new record left out of the names would throw here. */
    @Test
    void everyMessageCrossesAsItWas() throws IOException {
        ParamKey key = new ParamKey(Coordinate.of("com.farm", "Farm"), "DELAY");
        List<PickerMessage> all = List.of(new Open(3, key, new Page(360, 640.5, 2.75, true)), new Ping(),
                new Finger(Move.DOWN, 12.5, 80), new Typed(2, "Élan « à demi » 🌾\nligne"), new Back(), new Leave(),
                new Next(), new Ready(), new Opened(3), new Pong(), new Saved(), new Refused("Non, désolé."),
                new Said("…"), new Closed());
        assertEquals(PickerMessage.class.getDeclaredClasses().length, all.size()
                + 4 /* the directions */ + 2 /* Page, Move */ + 2 /* Hello, Picture */);
        try (PickerLink program = program(); PickerLink here = core.join()) {
            for (PickerMessage each : all) {
                program.send(each);
                assertEquals(each, here.read());
                here.send(each);
                assertEquals(each, program.read());
            }
        }
    }

    @Test
    void whoeverHasNotTheTokenIsLetGoOfAndTheProgramStillJoins() throws IOException {
        try (Socket wrong = stranger(); Socket talks = stranger()) {
            byte[] hello = "{\"message\":\"hello\",\"token\":\"0\"}".getBytes(StandardCharsets.UTF_8);
            DataOutputStream out = new DataOutputStream(wrong.getOutputStream());
            out.writeInt(hello.length + 1);
            out.writeByte(0);
            out.write(hello);
            assertEquals(-1, wrong.getInputStream().read());
            byte[] pong = "{\"message\":\"pong\"}".getBytes(StandardCharsets.UTF_8);
            DataOutputStream other = new DataOutputStream(talks.getOutputStream());
            other.writeInt(pong.length + 1);
            other.writeByte(0);
            other.write(pong);
            assertEquals(-1, talks.getInputStream().read());
            assertFalse(core.isDone());
            try (PickerLink program = program(); PickerLink here = core.join()) {
                program.send(new Ready());
                assertEquals(new Ready(), here.read());
            }
        }
    }

    /** A timeout on each read would let one who sends a byte now and then keep the program out for good. */
    @Test
    void whoSaysLittleHoldsNobodyBackAndIsLetGoOfInTime() throws Exception {
        try (Socket slow = stranger(); Socket silent = stranger()) {
            slow.getOutputStream().write(0);
            long asked = System.nanoTime();
            Thread dribble = Thread.startVirtualThread(() -> {
                try {
                    while (true) {
                        Thread.sleep(500);
                        slow.getOutputStream().write(0);
                    }
                } catch (IOException | InterruptedException let) {
                    // Let go of.
                }
            });
            assertEquals(-1, silent.getInputStream().read());
            assertTrue(dribble.join(Duration.ofSeconds(3)), "it is let go of however often it says something");
            assertTrue(System.nanoTime() - asked < TimeUnit.SECONDS.toNanos(6));
            assertFalse(core.isDone());
        }
        try (Socket slow = stranger()) {
            slow.getOutputStream().write(0);
            long asked = System.nanoTime();
            try (PickerLink program = program(); PickerLink here = core.join()) {
                assertTrue(System.nanoTime() - asked < TimeUnit.SECONDS.toNanos(1), "the program waits for no stranger");
                program.send(new Ready());
                assertEquals(new Ready(), here.read());
            }
        }
    }

    @Test
    void howeverManyStrangersAreThereTheProgramJoins() throws IOException {
        List<Socket> strangers = new ArrayList<>();
        try {
            for (int each = 0; each < 40; each++) strangers.add(stranger());
            strangers.getFirst().setSoTimeout(1_000);
            assertEquals(-1, strangers.getFirst().getInputStream().read(), "too many: gone before its time is up");
            try (PickerLink program = program(); PickerLink here = core.join()) {
                program.send(new Ready());
                assertEquals(new Ready(), here.read());
                assertEquals(-1, strangers.getLast().getInputStream().read(), "none is left once it joined");
            }
        } finally {
            for (Socket each : strangers) each.close();
        }
    }

    @Test
    void aMessageTooLongClosesTheLine() throws IOException {
        try (Socket raw = stranger()) {
            DataOutputStream out = new DataOutputStream(raw.getOutputStream());
            byte[] hello = ("{\"message\":\"hello\",\"token\":\"" + TOKEN + "\"}").getBytes(StandardCharsets.UTF_8);
            out.writeInt(hello.length + 1);
            out.writeByte(0);
            out.write(hello);
            PickerLink here = core.join();
            out.writeInt(PickerLink.MOST + 1);
            IOException refused = assertThrows(IOException.class, here::read);
            assertTrue(refused.getMessage().contains(String.valueOf(PickerLink.MOST + 1)), refused.getMessage());
            assertEquals(-1, raw.getInputStream().read());
        }
    }

    /** The core says no more, and still hears what the program saved on its way out. */
    @Test
    void whoSaysNoMoreStillHears() throws IOException {
        try (PickerLink program = program(); PickerLink here = core.join()) {
            here.finish();
            assertThrows(EOFException.class, program::read);
            program.send(new Saved());
            assertEquals(new Saved(), here.read());
        }
    }

    @Test
    void theStartIsReadBackAndItsTokenNeverPrinted() throws IOException {
        PickerStart start = new PickerStart(4012, TOKEN, "/home/é/Bot", List.of("/a b.jar", "/c.jar"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        start.write(out);
        assertEquals(start, PickerStart.read(new ByteArrayInputStream(out.toByteArray())));
        assertThrows(IOException.class, () -> PickerStart.read(new ByteArrayInputStream(new byte[0])));
        assertFalse(start.toString().contains(TOKEN));
        assertFalse(new Hello(TOKEN).toString().contains(TOKEN));
    }
}
