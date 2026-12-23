// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.pilot.picker.PickerMessage.Back;
import com.botmaker.core.pilot.picker.PickerMessage.Closed;
import com.botmaker.core.pilot.picker.PickerMessage.Finger;
import com.botmaker.core.pilot.picker.PickerMessage.Move;
import com.botmaker.core.pilot.picker.PickerMessage.Next;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.Refused;
import com.botmaker.core.pilot.picker.PickerMessage.Saved;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.shared.tools.UserDirs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class PickersTest {

    private static final Page PAGE = new Page(360, 640, 2, false);
    private static final String ONE = "phone one";
    private static final String TWO = "phone two";
    private static final String THREE = "phone three";

    @TempDir
    Path root;

    private final AtomicLong now = new AtomicLong(-5_000);
    private final Pickers pickers = new Pickers(FakePicker.PROGRAM, dir -> List.of(), now::get);

    @AfterEach
    void close() {
        pickers.close();
    }

    /**
     * A core whose folder comes from its environment says it too: its program reads {@code BOTMAKER_HOME} first, so left
     * to itself it kept a phone's values where that core never looked.
     */
    @Test
    void theProgramKeepsValuesWhereThisProcessDoes() {
        String was = System.clearProperty(UserDirs.CONFIG_PROPERTY);
        try {
            List<String> command = Pickers.command(FakePicker.PROGRAM);
            assertTrue(command.contains("-D" + UserDirs.CONFIG_PROPERTY + "=" + UserDirs.config()), command::toString);
            assertTrue(command.contains("-D" + UserDirs.CACHE_PROPERTY + "=" + UserDirs.cache()), command::toString);
            assertTrue(command.contains("-D" + UserDirs.DATA_PROPERTY + "=" + UserDirs.data()), command::toString);
        } finally {
            if (was != null) System.setProperty(UserDirs.CONFIG_PROPERTY, was);
        }
    }

    /** One opened parameter, as its phone hears it. */
    private final class Heard {
        private final BlockingQueue<ToPhone> told = new LinkedBlockingQueue<>();
        private final Pickers.Session session;

        private Heard(String phone, String bot, String parameter) throws IOException {
            session = pickers.open(phone, Files.createDirectories(root.resolve(bot)),
                    new ParamKey(Coordinate.of("com.farm", "Farm"), parameter), PAGE, told::add);
        }

        private ToPhone next() throws InterruptedException {
            ToPhone next = told.poll(20, TimeUnit.SECONDS);
            assertNotNull(next, "nothing was told");
            return next;
        }

        /** The process that draws {@code parameter}, once it is shown. */
        private ProcessHandle shows(String parameter) throws InterruptedException {
            Picture picture = assertInstanceOf(Picture.class, next());
            String[] facts = new String(picture.facts(), StandardCharsets.UTF_8).split(" ");
            assertEquals(parameter, facts[1]);
            return ProcessHandle.of(Long.parseLong(facts[0])).orElseThrow();
        }

        private void refused(String why) throws InterruptedException {
            assertEquals(new Refused(why), next());
            assertEquals(new Closed(), next());
        }

        private void nothingMore() throws InterruptedException {
            assertNull(told.poll(300, TimeUnit.MILLISECONDS));
        }
    }

    private static void gone(ProcessHandle process) throws Exception {
        process.onExit().get(20, TimeUnit.SECONDS);
    }

    /** Ticks as the timer does, a second at a time, the program left the time to answer between two. */
    private void seconds(int count) throws InterruptedException {
        for (int each = 0; each < count; each++) {
            now.addAndGet(1_000);
            pickers.tick();
            Thread.sleep(20);
        }
    }

    private String left(String bot) throws IOException {
        return Files.readString(root.resolve(bot).resolve(FakePicker.LEFT));
    }

    @Test
    void anotherParameterOfTheBotIsDrawnByTheSameProgram() throws Exception {
        Heard delay = new Heard(ONE, "farm", "DELAY");
        ProcessHandle first = delay.shows("DELAY");
        delay.session.send(new Next());
        assertEquals(new Saved(), delay.next());
        delay.session.send(new Back());
        assertEquals(new Closed(), delay.next());

        Heard place = new Heard(ONE, "farm", "PLACE");
        assertEquals(first, place.shows("PLACE"));
        // The row before has no say any more.
        delay.session.send(new Back());
        place.nothingMore();
        delay.nothingMore();
    }

    /** Told to the row it was picked in: the next one's phone would take it for its own. */
    @Test
    void aPickKeptAfterThePhoneOpenedAnotherIsToldAsTheFirstRows() throws Exception {
        Heard delay = new Heard(ONE, FakePicker.KEEPS_LATE, "DELAY");
        delay.shows("DELAY");
        delay.session.send(new Next());
        Heard place = new Heard(ONE, FakePicker.KEEPS_LATE, "PLACE");
        assertEquals(new Saved(), delay.next());
        place.shows("PLACE");
        place.nothingMore();
    }

    @Test
    void aRowThatCannotBeDrawnIsSaidUnlessAnotherIsOpenByThen() throws Exception {
        new Heard(ONE, "farm", "DELAY").shows("DELAY");
        new Heard(ONE, "farm", FakePicker.UNDRAWN).refused(FakePicker.WHY);
        new Heard(ONE, "farm", FakePicker.UNDRAWN);
        new Heard(ONE, "farm", "PLACE").shows("PLACE");
    }

    @Test
    void anotherBotEndsTheFirstOnceItSaved() throws Exception {
        ProcessHandle first = new Heard(ONE, FakePicker.SAVES_SLOWLY, "DELAY").shows("DELAY");
        ProcessHandle second = new Heard(ONE, "mine", "DELAY").shows("DELAY");
        assertNotEquals(first, second);
        assertFalse(first.isAlive());
        assertEquals("ended by itself", left(FakePicker.SAVES_SLOWLY));
    }

    @Test
    void aThirdPhoneIsRefused() throws Exception {
        ProcessHandle one = new Heard(ONE, "farm", "DELAY").shows("DELAY");
        ProcessHandle two = new Heard(TWO, "farm", "DELAY").shows("DELAY");
        new Heard(THREE, "farm", "DELAY").refused("Two pickers are already open on this computer.");
        assertTrue(one.isAlive());
        assertTrue(two.isAlive());
        pickers.done(ONE);
        new Heard(THREE, "farm", "DELAY").shows("DELAY");
    }

    @Test
    void aPhoneThatIsAwayGivesItsPlaceUpToOneThatIsThere() throws Exception {
        ProcessHandle one = new Heard(ONE, "farm", "DELAY").shows("DELAY");
        Heard second = new Heard(TWO, "farm", "DELAY");
        ProcessHandle two = second.shows("DELAY");
        second.session.left();
        new Heard(THREE, "farm", "DELAY").shows("DELAY");
        gone(two);
        assertTrue(one.isAlive());
    }

    @Test
    void aProgramThatStopsIsSaid() throws Exception {
        Heard heard = new Heard(ONE, FakePicker.EXITS_ON_NEXT, "DELAY");
        ProcessHandle first = heard.shows("DELAY");
        heard.session.send(new Next());
        heard.refused("The picker stopped on the computer.");
        gone(first);
        assertNotEquals(first, new Heard(ONE, FakePicker.EXITS_ON_NEXT, "DELAY").shows("DELAY"));
        heard.nothingMore();
    }

    @Test
    void aProgramThatHangsIsEndedAndSaid() throws Exception {
        Heard heard = new Heard(ONE, FakePicker.HANGS, "DELAY");
        ProcessHandle program = heard.shows("DELAY");
        seconds(10);
        heard.nothingMore();
        assertTrue(program.isAlive());
        seconds(1);
        heard.refused("The picker stopped answering on the computer.");
        gone(program);
    }

    @Test
    void aProgramThatAnswersIsKeptHoweverLong() throws Exception {
        Heard heard = new Heard(ONE, "farm", "DELAY");
        ProcessHandle program = heard.shows("DELAY");
        seconds(90);
        heard.nothingMore();
        assertTrue(program.isAlive());
    }

    @Test
    void aPhoneFindsItsProgramAgainForAMinute() throws Exception {
        Heard before = new Heard(ONE, "farm", "DELAY");
        ProcessHandle program = before.shows("DELAY");
        before.session.send(new Finger(Move.DOWN, 5, 5));
        before.session.left();
        // Its line is gone: what it still sent counts for nothing.
        before.session.send(new Finger(Move.UP, 5, 5));
        seconds(50);
        Heard back = new Heard(ONE, "farm", "DELAY");
        assertEquals(program, back.shows("DELAY"));
        // The old line found dead only now: the phone is there all the same.
        before.session.left();
        seconds(61);
        assertTrue(program.isAlive());

        back.session.left();
        seconds(59);
        assertTrue(program.isAlive());
        seconds(1);
        gone(program);
        assertEquals("DOWN\nCANCEL\nCANCEL\nended by itself", left("farm"));
        before.nothingMore();
        back.nothingMore();
    }

    @Test
    void aBotThatCannotBeBoundSaysWhyOnce() throws Exception {
        Heard heard = new Heard(ONE, FakePicker.UNBOUND, "DELAY");
        heard.refused(FakePicker.WHY);
        heard.nothingMore();
        pickers.close();
        assertEquals("ended by itself", left(FakePicker.UNBOUND));
    }

    @Test
    void aProgramThatNeverStartsDrawingIsSaid() throws Exception {
        new Heard(ONE, FakePicker.EXITS_AT_ONCE, "DELAY").refused("The picker did not start on the computer.");
        Heard silent = new Heard(TWO, FakePicker.NEVER_JOINS, "DELAY");
        seconds(59);
        silent.nothingMore();
        seconds(1);
        silent.refused("The picker did not start on the computer.");
    }

    @Test
    void librariesThatDoNotResolveAreSaid() throws Exception {
        try (Pickers without = new Pickers(FakePicker.PROGRAM, dir -> {
            throw new IOException("Its libraries did not resolve: farm.jar");
        }, now::get)) {
            BlockingQueue<ToPhone> told = new LinkedBlockingQueue<>();
            without.open(ONE, root, new ParamKey(Coordinate.of("com.farm", "Farm"), "DELAY"), PAGE, told::add);
            assertEquals(new Refused("Its libraries did not resolve: farm.jar"), told.poll(5, TimeUnit.SECONDS));
            assertEquals(new Closed(), told.poll(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void closingEndsThemAllEvenOneThatWillNot() throws Exception {
        ProcessHandle good = new Heard(ONE, "farm", "DELAY").shows("DELAY");
        ProcessHandle stubborn = new Heard(TWO, FakePicker.NEVER_ENDS, "DELAY").shows("DELAY");
        pickers.close();
        assertFalse(good.isAlive());
        assertFalse(stubborn.isAlive());
        assertEquals("ended by itself", left("farm"));
        new Heard(ONE, "farm", "DELAY").refused("The picker did not start on the computer.");
    }
}
