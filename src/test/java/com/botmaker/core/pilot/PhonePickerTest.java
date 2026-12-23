// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jetty.websocket.api.Callback;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One phone's picker: what it is told, in order, and what reaches the program that draws. */
class PhonePickerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, 7};

    /** What the phone hears: a picker message as {@code param state why}, a picture as {@code picture}. */
    private final List<String> heard = new ArrayList<>();
    private final List<byte[]> pictures = new ArrayList<>();
    private final SendQueue out = new SendQueue(new SendQueue.Link() {
        @Override public void text(String text, Callback done) {
            JsonNode message = json(text);
            heard.add(message.path("param").asText() + " " + message.path("state").asText()
                    + (message.path("why").isNull() ? "" : " " + message.path("why").asText()));
            done.succeed();
        }

        @Override public void binary(ByteBuffer bytes, Callback done) {
            byte[] frame = new byte[bytes.remaining()];
            bytes.get(frame);
            heard.add("picture");
            pictures.add(frame);
            done.succeed();
        }

        @Override public void giveUp() {}
    });

    /** A program's session: what it was sent, and whether its phone left. */
    private static final class Drawn implements Pickers.Session {
        private final List<FromPhone> sent = new ArrayList<>();
        private int left;

        @Override public void send(FromPhone message) { sent.add(message); }
        @Override public void left() { left++; }
    }

    private final class Offering implements PilotBots {
        private final List<Object> phones = new ArrayList<>();
        private final List<Page> pages = new ArrayList<>();
        private final List<Object> done = new ArrayList<>();
        private Drawn session = new Drawn();
        private Consumer<ToPhone> told;

        @Override public List<Bot> bots() { return NONE.bots(); }
        @Override public List<PhoneParameter> params(String bot) { return List.of(); }
        @Override public List<PhoneParameter> set(String bot, String param, Optional<String> typed) {
            return List.of();
        }
        @Override public String start(String bot) { return "run-1"; }

        @Override public Pickers.Session openPicker(Object phone, String bot, String param, Page page,
                                                    Consumer<ToPhone> told) {
            if (!bot.equals("farmer")) throw new IllegalArgumentException(GONE);
            if (param.equals("BROKEN")) throw new IllegalStateException("broken");
            phones.add(phone);
            pages.add(page);
            this.told = told;
            return session;
        }

        @Override public void pickerDone(Object phone) { done.add(phone); }
    }

    private final Offering bots = new Offering();
    private final Deque<Runnable> jobs = new ArrayDeque<>();
    private final PhonePicker picker = new PhonePicker(bots, out, jobs::add, "line-1");

    private void said(String json) {
        JsonNode node = json(json);
        picker.command(PilotCommand.from(node.path("cmd").asText()).orElseThrow(), node);
    }

    private void open(String param, String more) {
        said("""
                {"cmd":"open-picker","bot":"farmer","param":"%s","width":360,"height":640,"scale":2.5,"dark":true%s}"""
                .formatted(param, more));
    }

    private void work() {
        while (!jobs.isEmpty()) jobs.poll().run();
    }

    private void opened(String param) {
        open(param, "");
        work();
    }

    private static Picture picture(int number, byte[] jpeg) {
        return new Picture(("{\"picture\":" + number + "}").getBytes(StandardCharsets.UTF_8), jpeg);
    }

    private static JsonNode json(String text) {
        try {
            return JSON.readTree(text);
        } catch (IOException e) {
            throw new AssertionError(text, e);
        }
    }

    @Test
    void openingIsSaidAtOnceAndOpenJustBeforeItsFirstPicture() {
        opened("ROUTE");
        assertEquals(List.of("ROUTE opening"), heard);
        assertEquals(List.of(new Page(360, 640, 2.5, true)), bots.pages);
        assertEquals(List.of("line-1"), bots.phones);

        bots.told.accept(picture(1, JPEG));
        bots.told.accept(picture(2, JPEG));
        assertEquals(List.of("ROUTE opening", "ROUTE open", "picture", "picture"), heard);
    }

    @Test
    void aPictureIsItsMarkerItsFactsAndItsJpeg() {
        opened("ROUTE");
        bots.told.accept(picture(17, JPEG));
        bots.told.accept(picture(18, new byte[0]));
        byte[] facts = "{\"picture\":17}".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(ByteBuffer.allocate(5 + facts.length + 3).put((byte) 4).putInt(facts.length).put(facts)
                .put(JPEG).array(), pictures.getFirst());
        assertEquals(5 + facts.length, pictures.get(1).length, "a hidden one has no JPEG");
    }

    @Test
    void theNextPictureIsAskedForOnceTheLastIsSeen() {
        opened("ROUTE");
        said("{\"cmd\":\"seen-picture\",\"picture\":1}");
        bots.told.accept(picture(1, JPEG));
        bots.told.accept(picture(2, JPEG));
        said("{\"cmd\":\"seen-picture\",\"picture\":1}");
        said("{\"cmd\":\"seen-picture\"}");
        assertEquals(List.of(), bots.session.sent);
        said("{\"cmd\":\"seen-picture\",\"picture\":2}");
        said("{\"cmd\":\"seen-picture\",\"picture\":2}");
        assertEquals(List.of(new Next()), bots.session.sent);
    }

    @Test
    void whatThePhoneDoesReachesTheProgram() {
        opened("ROUTE");
        said("{\"cmd\":\"finger\",\"do\":\"down\",\"x\":10.5,\"y\":20}");
        said("{\"cmd\":\"finger\",\"do\":\"cancel\",\"x\":10,\"y\":20}");
        said("{\"cmd\":\"finger\",\"do\":\"pinch\",\"x\":10,\"y\":20}");
        said("{\"cmd\":\"typed\",\"field\":2,\"text\":\"\"}");
        said("{\"cmd\":\"typed\",\"field\":2}");
        said("{\"cmd\":\"picker-back\"}");
        said("{\"cmd\":\"close-picker\"}");
        work();
        assertEquals(List.of(new Finger(Move.DOWN, 10.5, 20), new Finger(Move.CANCEL, 10, 20), new Typed(2, ""),
                new Back(), new Leave()), bots.session.sent);
        said("{\"cmd\":\"finger\",\"do\":\"down\",\"x\":1,\"y\":2}");
        assertEquals(5, bots.session.sent.size(), "closed: nothing is there to touch");
        assertEquals(List.of(), bots.done, "what draws is kept for the bot's next parameter");
    }

    @Test
    void withNothingOpenNothingIsDone() {
        said("{\"cmd\":\"finger\",\"do\":\"down\",\"x\":10,\"y\":20}");
        said("{\"cmd\":\"typed\",\"field\":2,\"text\":\"x\"}");
        said("{\"cmd\":\"picker-back\"}");
        said("{\"cmd\":\"seen-picture\",\"picture\":1}");
        said("{\"cmd\":\"close-picker\",\"done\":true}");
        work();
        picker.left();
        picker.done();
        assertEquals(List.of(), heard);
        assertEquals(List.of(), bots.done);
    }

    @Test
    void whatIsPickedIsSaidKeptOrNot() {
        opened("ROUTE");
        bots.told.accept(picture(1, JPEG));
        heard.clear();
        bots.told.accept(new Saved());
        bots.told.accept(new Refused("It was changed on the computer."));
        bots.told.accept(new Said("That opens on the computer only."));
        bots.told.accept(new Closed());
        assertEquals(List.of("ROUTE saved", "ROUTE refused It was changed on the computer.",
                "ROUTE said That opens on the computer only.", "ROUTE ended"), heard);
        said("{\"cmd\":\"picker-back\"}");
        assertEquals(List.of(), bots.session.sent, "it closed itself");
    }

    @Test
    void anEndRightAfterARefusalSaysItsReason() {
        opened("ROUTE");
        bots.told.accept(new Refused("Two are open."));
        bots.told.accept(new Closed());
        assertEquals("ROUTE ended Two are open.", heard.getLast());
    }

    @Test
    void whatCannotBeOpenedEndsWithItsReason() {
        said("{\"cmd\":\"open-picker\",\"bot\":\"/etc\",\"param\":\"ROUTE\",\"width\":360,\"height\":640,\"scale\":1}");
        work();
        assertEquals(List.of("ROUTE opening", "ROUTE ended " + PilotBots.GONE), heard);
        heard.clear();
        opened("BROKEN");
        assertTrue(heard.getLast().startsWith("BROKEN ended It did not work on the computer"), heard.toString());
    }

    @Test
    void aPageOfNoSizeOrTooLargeIsRefused() {
        for (String size : List.of("\"width\":0,\"height\":640,\"scale\":1", "\"width\":360,\"height\":4001,\"scale\":0.5",
                "\"width\":360,\"height\":640,\"scale\":0", "\"width\":-1,\"height\":640,\"scale\":1",
                "\"width\":2000,\"height\":640,\"scale\":3", "\"width\":1e999,\"height\":640,\"scale\":1",
                "\"width\":\"wide\",\"height\":640,\"scale\":1", "\"height\":640,\"scale\":1")) {
            heard.clear();
            said("{\"cmd\":\"open-picker\",\"bot\":\"farmer\",\"param\":\"ROUTE\"," + size + "}");
            work();
            assertTrue(heard.getLast().startsWith("ROUTE ended "), size + " " + heard);
        }
        assertEquals(List.of(), bots.phones);
    }

    @Test
    void whatIsDoneBeforeTheOpeningAnsweredCountsOnceAPictureCame() {
        PhonePicker[] phone = new PhonePicker[1];
        PilotBots early = new PilotBots() {
            @Override public List<Bot> bots() { return List.of(); }
            @Override public List<PhoneParameter> params(String bot) { return List.of(); }
            @Override public List<PhoneParameter> set(String b, String p, Optional<String> t) { return List.of(); }
            @Override public String start(String bot) { return ""; }

            @Override public Pickers.Session openPicker(Object by, String bot, String param, Page page,
                                                        Consumer<ToPhone> told) {
                Pickers.Session session = bots.openPicker(by, bot, param, page, told);
                phone[0].command(PilotCommand.PICKER_BACK, json("{}"));   // nothing was shown to go back from
                told.accept(picture(1, JPEG));
                phone[0].command(PilotCommand.SEEN_PICTURE, json("{\"picture\":1}"));
                return session;
            }
        };
        phone[0] = new PhonePicker(early, out, Runnable::run, "line-1");
        phone[0].command(PilotCommand.OPEN_PICKER,
                json("{\"bot\":\"farmer\",\"param\":\"ROUTE\",\"width\":360,\"height\":640,\"scale\":1}"));
        assertEquals(List.of(new Next()), bots.session.sent);
    }

    @Test
    void theRowBeforeSaysItsPickWasKeptAndShowsNothingMore() {
        opened("ROUTE");
        Consumer<ToPhone> route = bots.told;
        route.accept(picture(1, JPEG));
        opened("PLACES");
        heard.clear();
        route.accept(new Saved());
        route.accept(picture(2, JPEG));
        assertEquals(List.of("ROUTE saved"), heard);
        said("{\"cmd\":\"seen-picture\",\"picture\":1}");
        said("{\"cmd\":\"seen-picture\",\"picture\":2}");
        assertEquals(List.of(), bots.session.sent, "a number of the row before asks nothing of this one");
    }

    @Test
    void aDroppedLineLeavesTheProgramWaitingAndARevokedPhoneEndsIt() {
        open("ROUTE", ",\"phone\":\"my-phone\"");
        work();
        assertEquals(List.of("my-phone"), bots.phones);
        picker.left();
        assertEquals(1, bots.session.left);
        assertEquals(List.of(), bots.done);

        picker.done();
        assertEquals(List.of("my-phone"), bots.done);
    }

    @Test
    void aPhoneGoneAfterClosingTheParameterStillLeavesTheProgram() {
        opened("ROUTE");
        said("{\"cmd\":\"close-picker\"}");
        work();
        picker.left();
        assertEquals(1, bots.session.left);
    }

    @Test
    void leavingTheBotsPageEndsTheProgram() {
        opened("ROUTE");
        said("{\"cmd\":\"close-picker\",\"done\":true}");
        work();
        assertEquals(List.of("line-1"), bots.done);
    }

    @Test
    void aPhoneGoneBeforeItsOpeningOpensNothing() {
        open("ROUTE", "");
        picker.left();
        work();
        assertEquals(List.of(), bots.phones);
    }

    @Test
    void anIdTooLongIsNotKept() {
        open("ROUTE", ",\"phone\":\"" + "a".repeat(65) + "\"");
        work();
        assertEquals(List.of("line-1"), bots.phones);
    }
}
