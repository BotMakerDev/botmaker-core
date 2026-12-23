// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import com.botmaker.bot.params.ParamKey;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * What the core and the program that draws a parameter say to each other over a {@link PickerLink}. Places and sizes
 * are a phone's points.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "message")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PickerMessage.Open.class, name = "open"),
        @JsonSubTypes.Type(value = PickerMessage.Ping.class, name = "ping"),
        @JsonSubTypes.Type(value = PickerMessage.Finger.class, name = "finger"),
        @JsonSubTypes.Type(value = PickerMessage.Typed.class, name = "typed"),
        @JsonSubTypes.Type(value = PickerMessage.Back.class, name = "back"),
        @JsonSubTypes.Type(value = PickerMessage.Leave.class, name = "leave"),
        @JsonSubTypes.Type(value = PickerMessage.Next.class, name = "next"),
        @JsonSubTypes.Type(value = PickerMessage.Hello.class, name = "hello"),
        @JsonSubTypes.Type(value = PickerMessage.Ready.class, name = "ready"),
        @JsonSubTypes.Type(value = PickerMessage.Opened.class, name = "opened"),
        @JsonSubTypes.Type(value = PickerMessage.Pong.class, name = "pong"),
        @JsonSubTypes.Type(value = PickerMessage.Saved.class, name = "saved"),
        @JsonSubTypes.Type(value = PickerMessage.Refused.class, name = "refused"),
        @JsonSubTypes.Type(value = PickerMessage.Said.class, name = "said"),
        @JsonSubTypes.Type(value = PickerMessage.Closed.class, name = "closed")})
public sealed interface PickerMessage {

    /** From the core to the program. */
    sealed interface ToProgram extends PickerMessage {}

    /** From the phone, which the core only carries. */
    sealed interface FromPhone extends ToProgram {}

    /** From the program to the core. */
    sealed interface FromProgram extends PickerMessage {}

    /** What the phone that opened the parameter is told. */
    sealed interface ToPhone extends FromProgram {}

    /**
     * Show {@code parameter} and send its picture; the row shown before is left first.
     *
     * @param number echoed by {@link Opened}, so what is still said of the row before is known as such
     */
    record Open(int number, ParamKey parameter, Page page) implements ToProgram {}

    /** Answered by {@link Pong} from the thread that draws, so one that hangs does not answer. */
    record Ping() implements ToProgram {}

    record Finger(Move move, double x, double y) implements FromPhone {}

    /** The whole text of a field, by its id in the last picture. */
    record Typed(int field, String text) implements FromPhone {}

    /** Close the topmost window; with none over the row, leave the row. */
    record Back() implements FromPhone {}

    /** Leave the row, whatever is open over it. */
    record Leave() implements FromPhone {}

    /** The last picture is shown: send another as soon as something else shows. */
    record Next() implements FromPhone {}

    /** The program's first message, with the token it was given. */
    record Hello(String token) implements FromProgram {
        @Override
        public String toString() {
            return "Hello[]";
        }
    }

    /** The bot is bound: a parameter may be opened. */
    record Ready() implements FromProgram {}

    /** The row before is left; what follows is of {@link Open} {@code number}. */
    record Opened(int number) implements FromProgram {}

    record Pong() implements FromProgram {}

    /**
     * What shows now.
     *
     * @param facts JSON for the phone, UTF-8
     * @param jpeg  empty while nothing of it may leave this PC
     */
    record Picture(byte[] facts, byte[] jpeg) implements ToPhone {}

    /** What was picked is written. */
    record Saved() implements ToPhone {}

    /** What was picked is not kept, or the parameter could not be opened; a sentence. */
    record Refused(String why) implements ToPhone {}

    /** A line the plugin says about what it does, as in Studio's status bar. */
    record Said(String line) implements ToPhone {}

    /** The row is left; nothing more is told of it. */
    record Closed() implements ToPhone {}

    /** The phone's page: its size, how many pixels make one of its points, and its theme. */
    record Page(double width, double height, double scale, boolean dark) {}

    enum Move { DOWN, MOVE, UP, CANCEL }
}
