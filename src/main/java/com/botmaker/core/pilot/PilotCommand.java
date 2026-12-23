// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import java.util.Optional;

/**
 * The control commands the phone can send over the pilot socket — the {@code cmd} field of an inbound JSON
 * frame, as a closed set.
 *
 * <p>The tokens are a wire format shared with the BotMaker phone app, which lives outside this repo, so they are
 * <b>unchanged</b>: this adds a name and a total parse, not a new protocol. {@link #from(String)} returning
 * empty is the same "ignore silently" the old {@code default} arm did — an older phone build, or a newer one
 * sending something this host predates, must not drop the connection.
 */
public enum PilotCommand {

    /** Run the bot. */
    START("start"),
    /** Stop the running bot. */
    STOP("stop"),
    /** Suspend execution, leaving the session up. */
    PAUSE("pause"),
    /** Resume after {@link #PAUSE}. */
    RESUME("resume"),
    /** Arm or disarm manual pointer control for this connection. */
    INTERACT("interact"),
    /** One manual gesture; only honoured while {@link #INTERACT} is armed. */
    INPUT("input"),
    /**
     * The client naming what it can decode: {@code {"cmd":"hello","accept":["h264"]}}. Optional, and its
     * absence is the answer for every build that predates it — a client that never says hello is served the
     * JPEG frames it has always been served, which is why the H.264 stream needed no change to the JPEG
     * framing and no version number anywhere.
     */
    HELLO("hello"),
    /**
     * The client picking, for itself alone, which of the listed runs it is shown: {@code {"cmd":"select","run":id}},
     * or no {@code run} for the default. A phone that never selects is shown the run the open project holds, else the
     * first listed.
     */
    SELECT("select"),
    /**
     * The client opening or closing its overview: {@code {"cmd":"overview","on":true}}. While on, it is sent a
     * {@code thumb} of every listed run that has a picture, at most one a second each. A phone that never sends it is
     * sent none.
     */
    OVERVIEW("overview"),
    /**
     * The client leaving its live screen for another page of the app, or back: {@code {"cmd":"watch","on":false}}.
     * While off it stays connected and hears everything but the picture, which is then not grabbed for it. A phone
     * that never sends it watches.
     */
    WATCH("watch"),
    /**
     * The client answering an open question of a {@code status} message: {@code {"cmd":"answer","ask":7,"value":"64"}}.
     * Taken once, whichever client answers first; a later one is told why in a {@code notice}.
     */
    ANSWER("answer"),
    /** The client asking which bots this PC has: {@code {"cmd":"bots"}}, answered by a {@code bots} message. */
    BOTS("bots"),
    /**
     * The client asking the parameters of a bot of that list: {@code {"cmd":"params","bot":id}}, answered by a
     * {@code params} message, which may take the time of a build.
     */
    PARAMS("params"),
    /**
     * The client giving a parameter a value as a person types it: {@code {"cmd":"set","bot":id,"param":key,"value":"5"}},
     * or no {@code value} for its author's again. Answered by a {@code params} message, which says why when refused.
     */
    SET("set"),
    /** The client starting one run of a bot, {@code {"cmd":"start-bot","bot":id}}, answered by a {@code started}. */
    START_BOT("start-bot"),
    /**
     * The client opening the own editor of a parameter whose {@code kind} is {@code picker}:
     * {@code {"cmd":"open-picker","bot":id,"param":key,"width":360,"height":640,"scale":2.6,"dark":true}}, its page in its
     * own points and how many pixels make one. Answered by {@code picker} messages, and by pictures of it behind
     * {@link PhonePicker#BINARY_PICKER}. A {@code phone}, any words of its own up to 64 characters, stands for the same
     * phone when its line drops and it opens the parameter again; without one, each connection is a phone.
     */
    OPEN_PICKER("open-picker"),
    /**
     * The client's finger on the picker, in its page's points: {@code {"cmd":"finger","do":"down","x":10,"y":20}}, or
     * {@code move}, {@code up} and {@code cancel}. Nothing with no picker open.
     */
    FINGER("finger"),
    /** The whole text of a field, by its id in the last picture: {@code {"cmd":"typed","field":2,"text":"Farm"}}. */
    TYPED("typed"),
    /** The phone's back button: the picker's topmost window closes, or with none over it the picker. */
    PICKER_BACK("picker-back"),
    /**
     * The client showing a picture, by its number: {@code {"cmd":"seen-picture","picture":17}}. The next one is sent only
     * after it, once something else shows.
     */
    SEEN_PICTURE("seen-picture"),
    /**
     * The client leaving the picker: {@code {"cmd":"close-picker"}}. With {@code "done":true} it left the bot's page too,
     * so what draws ends rather than wait for the next parameter.
     */
    CLOSE_PICKER("close-picker");

    private final String token;

    PilotCommand(String token) {
        this.token = token;
    }

    /** The value of the frame's {@code cmd} field. Part of the wire format; do not change. */
    public String token() {
        return token;
    }

    /** The command {@code token} names, or empty for one this host does not implement. */
    public static Optional<PilotCommand> from(String token) {
        if (token == null) return Optional.empty();
        for (PilotCommand command : values()) {
            if (command.token.equals(token)) return Optional.of(command);
        }
        return Optional.empty();
    }
}
