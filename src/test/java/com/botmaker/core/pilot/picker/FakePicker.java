// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.core.pilot.picker.PickerMessage.Back;
import com.botmaker.core.pilot.picker.PickerMessage.Closed;
import com.botmaker.core.pilot.picker.PickerMessage.Finger;
import com.botmaker.core.pilot.picker.PickerMessage.Next;
import com.botmaker.core.pilot.picker.PickerMessage.Open;
import com.botmaker.core.pilot.picker.PickerMessage.Opened;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.Ping;
import com.botmaker.core.pilot.picker.PickerMessage.Pong;
import com.botmaker.core.pilot.picker.PickerMessage.Ready;
import com.botmaker.core.pilot.picker.PickerMessage.Refused;
import com.botmaker.core.pilot.picker.PickerMessage.Saved;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A picker's program that draws nothing: a picture's facts are its process and the parameter's id. The name of the
 * bot's folder says how it behaves, by one of the constants or, for any other, well.
 */
final class FakePicker {

    static final String UNBOUND = "unbound";
    static final String NEVER_JOINS = "never-joins";
    static final String EXITS_AT_ONCE = "exits-at-once";
    static final String EXITS_ON_NEXT = "exits-on-next";
    static final String HANGS = "hangs";
    static final String NEVER_ENDS = "never-ends";
    static final String SAVES_SLOWLY = "saves-slowly";
    static final String KEEPS_LATE = "keeps-late";

    /** The id of a parameter that cannot be drawn, whatever the bot. */
    static final String UNDRAWN = "UNDRAWN";

    static final String WHY = "The bot's plugins could not be loaded.";
    /** Written in the bot's folder on its way out: each finger lifted by the core, and that it ended by itself. */
    static final String LEFT = "left.txt";

    static final PickerProgram PROGRAM = new PickerProgram() {
        @Override
        public String mainClass() {
            return FakePicker.class.getName();
        }

        @Override
        public List<String> options() {
            return List.of("-Xmx64m", "-XX:TieredStopAtLevel=1");
        }
    };

    private FakePicker() {}

    public static void main(String[] args) throws Exception {
        PickerStart start = PickerStart.read(System.in);
        Path bot = Path.of(start.bot());
        String behaves = bot.getFileName().toString();
        if (behaves.equals(EXITS_AT_ONCE)) return;
        if (behaves.equals(NEVER_JOINS)) Thread.sleep(Long.MAX_VALUE);
        StringBuilder heard = new StringBuilder();
        try (PickerLink link = PickerLink.join(start)) {
            link.send(behaves.equals(UNBOUND) ? new Refused(WHY) : new Ready());
            while (true) {
                switch (link.read()) {
                    case Open open -> {
                        link.send(new Opened(open.number()));
                        if (open.parameter().id().equals(UNDRAWN)) {
                            // Time for its phone to open another meanwhile.
                            Thread.sleep(300);
                            link.send(new Refused(WHY));
                            link.send(new Closed());
                            continue;
                        }
                        link.send(new Picture((ProcessHandle.current().pid() + " " + open.parameter().id())
                                .getBytes(StandardCharsets.UTF_8), new byte[] {1}));
                    }
                    case Ping ignored -> {
                        if (!behaves.equals(HANGS)) link.send(new Pong());
                    }
                    case Back ignored -> link.send(new Closed());
                    case Next ignored -> {
                        if (behaves.equals(EXITS_ON_NEXT)) System.exit(3);
                        if (behaves.equals(KEEPS_LATE)) Thread.sleep(300);
                        link.send(new Saved());
                    }
                    case Finger finger -> heard.append(finger.move()).append('\n');
                    default -> { }
                }
            }
        } catch (IOException ended) {
            if (behaves.equals(NEVER_ENDS)) Thread.sleep(Long.MAX_VALUE);
            if (behaves.equals(SAVES_SLOWLY)) Thread.sleep(2_500);
            Files.writeString(bot.resolve(LEFT), heard + "ended by itself");
        }
    }
}
