// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A client that dies without saying so must stop counting, or quit_core is refused for a Studio long gone. */
class ChannelEndsTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final CoreServer.Idle QUICK = new CoreServer.Idle(Duration.ofMinutes(10), Duration.ofMillis(50));

    @Test
    void aClientKilledWithoutClosingStopsCounting() throws Exception {
        try (CoreServer server = CoreServer.start(0, TOKEN, "1.0",
                new CoreServer.Hooks(QUICK, () -> false, channel -> { }, () -> { }))) {
            Socket studio = channel(server.port());
            assertEquals(1, server.clients());
            kill(studio);
            assertTrue(within(Duration.ofSeconds(5), server::clients), "still counted: " + server.clients());
        }
    }

    @Test
    void aCloseHandlerThatThrowsLeavesTheHeartbeatGoing() throws Exception {
        CoreServer.Hooks throwing = new CoreServer.Hooks(QUICK, () -> false,
                channel -> channel.onClose(() -> {
                    throw new IllegalStateException("a handler that fails");
                }), () -> { });
        try (CoreServer server = CoreServer.start(0, TOKEN, "1.0", throwing)) {
            Socket first = channel(server.port());
            kill(first);
            assertTrue(within(Duration.ofSeconds(5), server::clients), "the first stays: " + server.clients());
            Socket second = channel(server.port());
            assertEquals(1, server.clients());
            kill(second);
            assertTrue(within(Duration.ofSeconds(5), server::clients), "the second stays: " + server.clients());
        }
    }

    /** A raw GET of the channel, read up to its first message, as Studio's {@link ChannelClient} opens one. */
    private static Socket channel(int port) throws Exception {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        OutputStream out = socket.getOutputStream();
        out.write(("GET " + CoreServer.STUDIO + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nAuthorization: Bearer "
                + TOKEN + "\r\n" + CoreServer.VERSION_HEADER + ": 1.0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null && !line.contains("\"channel\"")) {
            // the status line, the headers, the chunk size
        }
        return socket;
    }

    /** Ends the connection as a killed process does: a reset, no close of the stream. */
    private static void kill(Socket socket) throws Exception {
        socket.setSoLinger(true, 0);
        socket.close();
    }

    private static boolean within(Duration time, IntSupplier clients) throws InterruptedException {
        long until = System.nanoTime() + time.toNanos();
        while (System.nanoTime() < until) {
            if (clients.getAsInt() == 0) return true;
            Thread.sleep(20);
        }
        return false;
    }
}
