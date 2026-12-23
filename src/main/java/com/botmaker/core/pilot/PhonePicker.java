// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.PilotMessages.PickerState;
import com.botmaker.core.pilot.picker.PickerMessage.Back;
import com.botmaker.core.pilot.picker.PickerMessage.Closed;
import com.botmaker.core.pilot.picker.PickerMessage.Finger;
import com.botmaker.core.pilot.picker.PickerMessage.FromPhone;
import com.botmaker.core.pilot.picker.PickerMessage.Leave;
import com.botmaker.core.pilot.picker.PickerMessage.Move;
import com.botmaker.core.pilot.picker.PickerMessage.Next;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.Refused;
import com.botmaker.core.pilot.picker.PickerMessage.Said;
import com.botmaker.core.pilot.picker.PickerMessage.Saved;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.core.pilot.picker.PickerMessage.Typed;
import com.botmaker.core.pilot.picker.Pickers;
import com.botmaker.shared.Diag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.Executor;

/**
 * The parameter one connected phone has open in its own editor, drawn on this PC. It carries the phone's fingers and
 * text to what draws, and what is drawn to that phone alone. The next picture is asked for only once the phone says it
 * shows the last, so a slow line shows fewer pictures, never older ones.
 *
 * <p>Nothing is queued for the phone under this object's lock: a queue that gives the phone up ends this one.
 */
final class PhonePicker {

    /** The first byte of a picture's message: {@code PilotServer}'s H.264 tags are 2 and 3. */
    static final byte BINARY_PICKER = 4;

    /** The longest side of a page, in its points and in its pixels. */
    private static final int LARGEST = 4000;

    private static final int LONGEST_PHONE = 64;

    private static final String NO_SIZE = "The phone's page has no size this computer can draw.";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** One opening of one parameter; what is told of it names it, whatever is open by then. */
    private static final class Row {
        private final String bot;
        private final String param;
        private boolean drawn;
        /** Why what came just before was refused: a row that closes right after ends for that reason. */
        private String refused;

        private Row(String bot, String param) {
            this.bot = bot;
            this.param = param;
        }
    }

    private final PilotBots bots;
    private final SendQueue out;
    /** What opens and closes, in the order the phone asked: an opening may build the bot. */
    private final Executor jobs;
    private final String connection;

    private Object phone;
    /** The row the phone shows; none before the first, once it closed it, and when it could not be opened. */
    private volatile Row shown;
    /** What draws; none before its opening answered. */
    private Pickers.Session session;
    /** What the phone did on a picture that came before the opening answered. */
    private final List<FromPhone> early = new ArrayList<>();
    /** The last picture sent and not confirmed. */
    private OptionalInt sent = OptionalInt.empty();
    private boolean left;
    private boolean done;

    /** @param connection what stands for the phone when it names itself by nothing */
    PhonePicker(PilotBots bots, SendQueue out, Executor jobs, String connection) {
        this.bots = bots;
        this.out = out;
        this.jobs = jobs;
        this.connection = connection;
    }

    /** One of the picker's commands, as the phone sent it; one that says nothing it can do is ignored. */
    void command(PilotCommand cmd, JsonNode node) {
        switch (cmd) {
            case OPEN_PICKER -> {
                String named = node.path("phone").asText("");
                Object by = named.isBlank() || named.length() > LONGEST_PHONE ? connection : named;
                Page page = new Page(node.path("width").asDouble(0), node.path("height").asDouble(0),
                        node.path("scale").asDouble(0), node.path("dark").asBoolean(false));
                Row row = new Row(node.path("bot").asText(""), node.path("param").asText(""));
                jobs.execute(() -> open(by, row, page));
            }
            case CLOSE_PICKER -> {
                boolean leaves = node.path("done").asBoolean(false);
                jobs.execute(() -> close(leaves));
            }
            case FINGER -> {
                Move move = moveOf(node.path("do").asText(""));
                double x = node.path("x").asDouble(0);
                double y = node.path("y").asDouble(0);
                if (move != null && Double.isFinite(x) && Double.isFinite(y)) send(new Finger(move, x, y));
            }
            case TYPED -> {
                if (node.path("field").isInt() && node.path("text").isTextual()) {
                    send(new Typed(node.path("field").asInt(), node.path("text").asText()));
                }
            }
            case PICKER_BACK -> send(new Back());
            case SEEN_PICTURE -> {
                if (node.path("picture").isInt()) seen(node.path("picture").asInt());
            }
            default -> throw new IllegalArgumentException(cmd + " is not a picker's");
        }
    }

    private static Move moveOf(String word) {
        return switch (word) {
            case "down" -> Move.DOWN;
            case "move" -> Move.MOVE;
            case "up" -> Move.UP;
            case "cancel" -> Move.CANCEL;
            default -> null;
        };
    }

    private void open(Object by, Row row, Page page) {
        Pickers.Session before;
        synchronized (this) {
            if (left) return;
            before = session;
            if (before != null && !by.equals(phone)) {
                before.left();
                before = null;
            }
            session = null;
            early.clear();
            sent = OptionalInt.empty();
            phone = by;
            shown = row;
        }
        say(row, PickerState.OPENING, null);
        Pickers.Session opened;
        String refused = null;
        try {
            if (!drawable(page)) throw new IllegalArgumentException(NO_SIZE);
            opened = bots.openPicker(by, row.bot, row.param, page, message -> told(row, message));
        } catch (RuntimeException e) {
            refused = PilotBots.why(e);
            // What drew the row before draws still, for the next one the phone opens.
            opened = before;
        }
        synchronized (this) {
            session = opened;
            if (refused != null) shown = null;
            if (left) letGo();
            else if (session != null && refused == null) early.forEach(session::send);
            early.clear();
        }
        if (refused != null) say(row, PickerState.ENDED, refused);
    }

    private static boolean drawable(Page page) {
        return drawable(page.width(), page.scale()) && drawable(page.height(), page.scale());
    }

    private static boolean drawable(double side, double scale) {
        return side > 0 && scale > 0 && side <= LARGEST && side * scale <= LARGEST;
    }

    private synchronized void send(FromPhone message) {
        if (shown == null) return;
        if (session != null) session.send(message);
        else if (shown.drawn) early.add(message);
    }

    private synchronized void seen(int picture) {
        if (sent.isEmpty() || sent.getAsInt() != picture) return;
        sent = OptionalInt.empty();
        send(new Next());
    }

    /** @param leaves whether the phone left the bot's page too, so what draws is not kept for another of its rows */
    private synchronized void close(boolean leaves) {
        send(new Leave());
        shown = null;
        if (leaves && phone != null) bots.pickerDone(phone);
    }

    /** The phone's line dropped: what draws waits a while for it. */
    void left() {
        end(false);
    }

    /** The phone is not to come back: what draws saves what was picked and ends. */
    void done() {
        end(true);
    }

    private synchronized void end(boolean forGood) {
        left = true;
        done |= forGood;
        shown = null;
        letGo();
    }

    private void letGo() {
        if (done && phone != null) bots.pickerDone(phone);
        else if (session != null) session.left();
    }

    /** What {@code row}'s phone is told, off whichever thread says it. */
    private void told(Row row, ToPhone message) {
        switch (message) {
            case Picture picture -> show(row, picture);
            case Saved ignored -> say(row, PickerState.SAVED, null);
            case Refused why -> say(row, PickerState.REFUSED, why.why());
            case Said line -> say(row, PickerState.SAID, line.line());
            case Closed ignored -> say(row, PickerState.ENDED, refusedJustBefore(row));
        }
        synchronized (this) {
            row.refused = message instanceof Refused why ? why.why() : null;
            if (message instanceof Closed && shown == row) shown = null;
        }
    }

    private synchronized String refusedJustBefore(Row row) {
        return row.refused;
    }

    private void show(Row row, Picture picture) {
        int number;
        try {
            number = JSON.readTree(picture.facts()).path("picture").asInt(-1);
        } catch (IOException e) {
            Diag.error("[Pilot] a picker's picture says nothing readable of itself: " + e.getMessage());
            return;
        }
        boolean first;
        synchronized (this) {
            if (shown != row) return;
            sent = OptionalInt.of(number);
            first = !row.drawn;
            row.drawn = true;
        }
        if (first) say(row, PickerState.OPEN, null);
        out.picture(framed(picture), () -> shown == row);
    }

    /** The tag, how long the facts are, the facts, and the picture itself: nothing while it may not leave this PC. */
    private static byte[] framed(Picture picture) {
        return ByteBuffer.allocate(1 + Integer.BYTES + picture.facts().length + picture.jpeg().length)
                .put(BINARY_PICKER).putInt(picture.facts().length).put(picture.facts()).put(picture.jpeg()).array();
    }

    private void say(Row row, PickerState state, String why) {
        out.text(PilotMessages.pickerJson(row.bot, row.param, state, why));
    }
}
