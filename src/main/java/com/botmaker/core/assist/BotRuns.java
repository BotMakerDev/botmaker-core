// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.assist;

import com.botmaker.core.event.CoreEvent;
import com.botmaker.core.run.RunEntries;
import com.botmaker.core.run.claims.RunRegistry;
import com.botmaker.core.run.claims.SeveralAsk;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * What runs the open bot for the run tools ({@link RunTools}): Studio's driver with a screen, the core itself without
 * one (plan phase 11). Each answers a sentence, or throws {@link IllegalArgumentException} with why not.
 */
public interface BotRuns {

    /** The open project's folder; empty with none open. */
    default Optional<Path> projectDir() {
        return Optional.empty();
    }

    /**
     * Whether the bot the call names is not open (plan {@code 2026-11-29-run-page-and-open-bots.md} phase 3): its runs
     * start apart, the run log hears none of them, so none is waited for.
     */
    default boolean notOpen() {
        return false;
    }

    /**
     * ▶ Run the bot, as the toolbar does, dealt a row of its pools with {@code pins} ({@code pool=value}; empty: the
     * dealer's pick).
     */
    String runBot(List<String> pins);

    /**
     * ▶ Run {@code entry}, a plugin's declared run, instead of the bot's {@code main}, as its toolbar button does,
     * with {@code arguments} as {@code RunEntry.arguments} checked them ({@code ""}: none), dealt with {@code pins}.
     */
    String runEntry(RunEntries.Declared entry, String arguments, List<String> pins);

    /**
     * Compiles once and starts the runs {@code ask} asks for, each dealt a row of its pools (spec
     * {@code 2026-11-15-run-claims-design.md} §5), or only counts them; answers what started, once it has.
     *
     * @throws IllegalArgumentException with why none started
     */
    default CoreEvent.RunsStarted runSeveral(SeveralAsk ask) {
        throw new IllegalArgumentException("Several runs at once are not served here.");
    }

    /** The live runs of this PC: where a run id names one of several runs, whichever process started it. */
    default RunRegistry registry() {
        return RunRegistry.ofThisPc();
    }

    /**
     * Turns the recording of the run as a video on or off: the run that goes, else the next one only, its pictures as
     * {@code look} says.
     *
     * @throws IllegalArgumentException with why it cannot record
     */
    default void record(boolean on, CoreEvent.Recording.Look look) {
        throw new IllegalArgumentException("Recording a run is not served here.");
    }

    /** How the recording stands, with the last video saved. */
    default CoreEvent.Recording recording() {
        return new CoreEvent.Recording(CoreEvent.Recording.State.OFF, "", "");
    }

    /** What the open bot's run asks its user now, oldest first (2026-12-18): {@code run_state} lists it. */
    default List<CoreEvent.InputAsked> asks() {
        return List.of();
    }

    /**
     * Answers the open ask {@code id} with {@code value}, as {@code AskAnswers.wire} reads it: the first answer wins,
     * whichever client gives it, and the others close.
     *
     * @return empty when the run took it, else why not
     */
    default Optional<String> answer(long id, String value) {
        return Optional.of("Nothing is asked here.");
    }

    /** Stops the run, the try or the debug session. */
    String stop();
}
