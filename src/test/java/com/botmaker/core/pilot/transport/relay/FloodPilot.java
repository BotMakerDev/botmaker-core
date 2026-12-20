// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.transport.relay;

import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A stand-in for the local Pilot server that floods: on {@code /ws} it takes any token, sends one text message, then
 * {@link #FRAMES} binary frames of {@link #FRAME} bytes, each as soon as the one before went out. Public because Jetty
 * calls its socket.
 */
public final class FloodPilot implements AutoCloseable {

    static final int FRAME = 64 * 1024;
    static final int FRAMES = 4000;

    private final Server server = new Server();
    /** Frames the flood handed to its socket and saw written. */
    final AtomicInteger written = new AtomicInteger();

    FloodPilot() throws Exception {
        ServerConnector connector = new ServerConnector(server);
        connector.setHost("127.0.0.1");
        connector.setPort(0);
        server.addConnector(connector);
        WebSocketUpgradeHandler sockets = WebSocketUpgradeHandler.from(server, container -> {
            container.setMaxBinaryMessageSize(4 * 1024 * 1024);
            container.addMapping("/ws", (request, response, callback) -> new Flood());
        });
        server.setHandler(sockets);
        server.start();
    }

    int port() {
        return ((ServerConnector) server.getConnectors()[0]).getLocalPort();
    }

    @Override
    public void close() throws Exception {
        server.stop();
    }

    /** One flooding socket. */
    public final class Flood implements Session.Listener.AutoDemanding {
        private volatile Session session;

        @Override
        public void onWebSocketOpen(Session opened) {
            session = opened;
            opened.sendText("{\"type\":\"runs\"}", Callback.from(this::next, failure -> { }));
        }

        private void next() {
            Session open = session;
            if (open == null || !open.isOpen() || written.get() >= FRAMES) return;
            // The next send is started off the callback's thread: a send that completes at once would nest deeper.
            open.sendBinary(ByteBuffer.allocate(FRAME), Callback.from(() -> {
                written.incrementAndGet();
                CompletableFuture.runAsync(this::next);
            }, failure -> { }));
        }
    }
}
