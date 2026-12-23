// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.core.pilot.picker.Pickers;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The bots of this PC a phone may set up and start, open here or not (plan {@code 2026-12-22-botmaker-phone-app.md}
 * phase 4). A bot is named by the id {@link #bots} gave it, and one that is not listed is refused. Every call may build
 * a bot, so none is made on a connection's own thread. What cannot be done is an {@link IllegalArgumentException} whose
 * message the phone shows.
 */
public interface PilotBots {

    /** No bots are offered: the phone is never told of any, and shows no way to them. */
    PilotBots NONE = new PilotBots() {
        @Override
        public List<Bot> bots() {
            return List.of();
        }

        @Override
        public List<PhoneParameter> params(String bot) {
            throw new IllegalArgumentException(GONE);
        }

        @Override
        public List<PhoneParameter> set(String bot, String param, Optional<String> typed) {
            throw new IllegalArgumentException(GONE);
        }

        @Override
        public String start(String bot) {
            throw new IllegalArgumentException(GONE);
        }
    };

    /** Why a bot that is not listed is refused. */
    String GONE = "That bot is not on this PC any more.";

    /** What the phone is told of a call that threw. */
    static String why(RuntimeException e) {
        return e instanceof IllegalArgumentException && e.getMessage() != null ? e.getMessage()
                : "It did not work on the computer: " + e;
    }

    /**
     * One bot of this PC.
     *
     * @param id   what a phone names it by, and nothing else
     * @param name what a person calls it, as its runs do
     */
    record Bot(String id, String name) {}

    List<Bot> bots();

    /** {@code bot}'s parameters with their values on this PC. */
    List<PhoneParameter> params(String bot);

    /**
     * Gives {@code param} of {@code bot} the value {@code typed}, or its author's again when empty.
     *
     * @param param the parameter's {@link PhoneParameter#key}, as it prints
     * @return the parameters as they are now
     */
    List<PhoneParameter> set(String bot, String param, Optional<String> typed);

    /** Starts one run of {@code bot} and answers its id. */
    String start(String bot);

    /**
     * Opens the own editor of {@code param} of {@code bot} for {@code phone}, one a {@link PhoneParameter.Control#PICKER}
     * says it has.
     *
     * @param phone the same for one phone however often its line drops
     * @param told  what the phone is told, from another thread or before this returns
     */
    default Pickers.Session openPicker(Object phone, String bot, String param, Page page, Consumer<ToPhone> told) {
        throw new IllegalArgumentException(GONE);
    }

    /** {@code phone} left the bot's page, or is not to come back: what draws for it saves and ends. */
    default void pickerDone(Object phone) {}
}
