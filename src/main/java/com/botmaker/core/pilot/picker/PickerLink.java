// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.core.CoreJson;
import com.botmaker.core.pilot.picker.PickerMessage.Hello;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Deque;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;

/**
 * The line between the core and one program that draws: a socket of this PC, since a plugin or a native library may
 * print on the program's output. Each frame is its length, a kind and its bytes: JSON, or a picture, whose facts and
 * JPEG travel together.
 *
 * <p>One thread reads; any may send.
 */
public final class PickerLink implements AutoCloseable {

    /** The largest frame taken: a picture weighs some tens of KB. */
    static final int MOST = 8 << 20;
    /** The same for one who has not shown the token yet, and how long they have to. */
    private static final int MOST_UNKNOWN = 1 << 10;
    private static final int UNKNOWN_MILLIS = 2_000;
    private static final int MOST_STRANGERS = 16;

    private static final byte JSON = 0;
    private static final byte PICTURE = 1;

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;

    private PickerLink(Socket socket) throws IOException {
        this.socket = socket;
        socket.setTcpNoDelay(true);
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
    }

    /** Where one program joins: this PC only, one of the free ports. */
    static ServerSocket listen() throws IOException {
        return new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
    }

    /** The program's end. */
    public static PickerLink join(PickerStart start) throws IOException {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), start.port());
        try {
            PickerLink link = new PickerLink(socket);
            link.send(new Hello(start.token()));
            return link;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    /**
     * The core's end: waits for the one whose first message holds {@code token}, then closes {@code server}. Anyone else
     * who joins is let go of. Each is listened to beside the others, so that one who says little or nothing holds no
     * other back.
     *
     * @throws IOException when {@code server} is closed
     */
    static PickerLink accept(ServerSocket server, String token) throws IOException {
        CompletableFuture<PickerLink> known = new CompletableFuture<>();
        Deque<Socket> unknown = new ConcurrentLinkedDeque<>();
        try {
            while (true) {
                Socket socket = server.accept();
                unknown.addLast(socket);
                // The program says who it is at once: the one here longest is the least likely to be it.
                if (unknown.size() > MOST_STRANGERS) letGo(unknown.pollFirst());
                CompletableFuture.delayedExecutor(UNKNOWN_MILLIS, TimeUnit.MILLISECONDS).execute(() -> {
                    if (unknown.remove(socket)) letGo(socket);
                });
                Thread.ofVirtual().name("picker-hello").start(() -> {
                    Optional<PickerLink> link = known(socket, token);
                    if (!unknown.remove(socket)) return;
                    if (link.isPresent() && known.complete(link.get())) letGo(server);
                    else letGo(socket);
                });
            }
        } catch (IOException closed) {
            unknown.forEach(PickerLink::letGo);
            unknown.clear();
            // Closed by who no longer waits for the program, which is let go of if it joins only now; or because it joined.
            if (known.completeExceptionally(closed)) throw closed;
            return known.join();
        }
    }

    private static Optional<PickerLink> known(Socket socket, String token) {
        try {
            PickerLink link = new PickerLink(socket);
            return link.read(MOST_UNKNOWN) instanceof Hello hello && same(hello.token(), token)
                    ? Optional.of(link) : Optional.empty();
        } catch (IOException stranger) {
            // Said nothing, or no message of ours.
            return Optional.empty();
        }
    }

    private static void letGo(Closeable line) {
        try {
            if (line != null) line.close();
        } catch (IOException e) {
            // Closed all the same.
        }
    }

    private static boolean same(String said, String token) {
        return said != null && MessageDigest.isEqual(said.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    public void send(PickerMessage message) throws IOException {
        byte[] first = message instanceof Picture picture ? picture.facts()
                : CoreJson.write(message).getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            if (message instanceof Picture picture) {
                out.writeInt(1 + Integer.BYTES + first.length + picture.jpeg().length);
                out.writeByte(PICTURE);
                out.writeInt(first.length);
                out.write(first);
                out.write(picture.jpeg());
            } else {
                out.writeInt(1 + first.length);
                out.writeByte(JSON);
                out.write(first);
            }
            out.flush();
        }
    }

    /**
     * The next message, waited for.
     *
     * @throws EOFException when the other end sends no more
     * @throws IOException  when the line broke, or what came is no message; the link is closed then
     */
    public PickerMessage read() throws IOException {
        return read(MOST);
    }

    private PickerMessage read(int most) throws IOException {
        try {
            int length = in.readInt();
            if (length < 1 || length > most) throw new IOException("A message of " + length + " bytes");
            byte kind = in.readByte();
            byte[] body = in.readNBytes(length - 1);
            if (body.length < length - 1) throw new EOFException("Cut in a message");
            return switch (kind) {
                case JSON -> CoreJson.read(new String(body, StandardCharsets.UTF_8), PickerMessage.class);
                case PICTURE -> picture(body);
                default -> throw new IOException("A message of kind " + kind);
            };
        } catch (EOFException ended) {
            // Left open: this end may still have something to send.
            throw ended;
        } catch (IllegalArgumentException e) {
            close();
            throw new IOException(e.getMessage(), e);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    private static Picture picture(byte[] body) throws IOException {
        DataInputStream parts = new DataInputStream(new ByteArrayInputStream(body));
        if (body.length < Integer.BYTES) throw new IOException("A picture of " + body.length + " bytes");
        int length = parts.readInt();
        if (length < 0 || length > parts.available()) throw new IOException("Facts of " + length + " bytes");
        return new Picture(parts.readNBytes(length), parts.readAllBytes());
    }

    /** Sends no more, and still reads what the other end says until it closes too. */
    void finish() {
        try {
            socket.shutdownOutput();
        } catch (IOException alreadyGone) {
            close();
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Gone either way.
        }
    }
}
