// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import org.eclipse.jetty.websocket.api.Callback;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.function.BooleanSupplier;

/**
 * One phone's outgoing messages: one write in flight at a time, in the order they were offered, and never
 * blocking the thread that offers them. A blocking send to a phone that stopped reading would hold the frame
 * loop, the run's telemetry and every other phone with it.
 *
 * <p>Both bounds are the point. Frames over the caller's limit are refused, so a slow link shows fewer pictures
 * rather than older ones. Text is not droppable (the run state and the video start are in it), so a phone more
 * than {@link #MAX_TEXTS} messages behind is given up on; it reconnects.
 */
final class SendQueue {

    /** The socket under the queue. Both writes return at once and report through {@code done}. */
    interface Link {
        void text(String text, Callback done);

        void binary(ByteBuffer bytes, Callback done);

        /** The phone is gone or hopelessly behind: drop it. */
        void giveUp();
    }

    static final int MAX_TEXTS = 500;

    /** A parameter's picture, which is no frame: a run's must not be refused for it, nor it for theirs. */
    private record Picture(byte[] bytes) {}

    private final Link link;
    /** Texts, frames as their bytes, and pictures. */
    private final ArrayDeque<Object> waiting = new ArrayDeque<>();
    private int texts;
    /** Frames offered and not yet written, the one in flight included. */
    private int frames;
    private boolean sending;
    private boolean dead;

    SendQueue(Link link) {
        this.link = link;
    }

    void text(String text) {
        boolean overflow;
        synchronized (this) {
            if (dead) return;
            overflow = texts >= MAX_TEXTS;
            if (!overflow) {
                texts++;
                waiting.add(text);
            }
        }
        if (overflow) die();
        else pump();
    }

    /**
     * Queues a text message unless {@code limit} texts are already waiting, so a message that can be missed (a
     * thumbnail) never grows the queue towards the overflow that ends the connection.
     *
     * @return false when it was refused
     */
    boolean textUnlessBusy(String text, int limit) {
        synchronized (this) {
            if (dead || texts >= limit) return false;
            texts++;
            waiting.add(text);
        }
        pump();
        return true;
    }

    /**
     * Queues a binary message unless {@code limit} are already waiting.
     *
     * @return false when it was refused: the phone is that far behind, or gone
     */
    boolean frame(byte[] payload, int limit) {
        return frame(payload, limit, () -> true);
    }

    /**
     * As {@link #frame(byte[], int)}, and refused unless {@code wanted} still holds at the moment of queueing:
     * a picture grabbed before the phone was shown another run must not follow the message that says so. The
     * caller changes what {@code wanted} reads before it queues that message.
     */
    boolean frame(byte[] payload, int limit, BooleanSupplier wanted) {
        synchronized (this) {
            if (dead || frames >= limit || !wanted.getAsBoolean()) return false;
            frames++;
            waiting.add(payload);
        }
        pump();
        return true;
    }

    /**
     * Queues a parameter's picture, whatever waits: another is made only once the phone says it shows this one, so they
     * do not pile up, and refusing one would leave the phone waiting for it. Refused unless {@code wanted} holds, as a
     * {@link #frame(byte[], int, BooleanSupplier)} is.
     */
    void picture(byte[] payload, BooleanSupplier wanted) {
        synchronized (this) {
            if (dead || !wanted.getAsBoolean()) return;
            waiting.add(new Picture(payload));
        }
        pump();
    }

    private void pump() {
        Object next;
        synchronized (this) {
            if (dead || sending) return;
            next = waiting.poll();
            if (next == null) return;
            sending = true;
        }
        Callback done = new Callback() {
            @Override
            public void succeed() {
                synchronized (SendQueue.this) {
                    sending = false;
                    if (next instanceof String) texts--;
                    else if (next instanceof byte[]) frames--;
                }
                pump();
            }

            @Override
            public void fail(Throwable x) {
                die();
            }
        };
        try {
            if (next instanceof String text) link.text(text, done);
            else if (next instanceof Picture picture) link.binary(ByteBuffer.wrap(picture.bytes()), done);
            else link.binary(ByteBuffer.wrap((byte[]) next), done);
        } catch (Exception e) {
            die();
        }
    }

    private void die() {
        synchronized (this) {
            if (dead) return;
            dead = true;
            waiting.clear();
        }
        link.giveUp();
    }
}
