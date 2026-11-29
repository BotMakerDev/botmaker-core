// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.agent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * How a run's {@code main} ended, when it threw (spec {@code 2026-11-29-bot-contract-design.md} §5.5): bot-api's
 * {@code Ending.fail(why)} is said as those words alone, any other exception as the JVM says it; and a called run
 * writes the words to the file its caller's host named ({@link #PROPERTY}), which the host answers the call by.
 *
 * <p>JDK only: it runs in the agent's bootstrap half, and a bot with no bot-api ends the way it always did.
 */
public final class RunEnd {

    /** The system property naming the file a called run writes its end words to. */
    public static final String PROPERTY = "botmaker.call.end";
    /** bot-api's {@code Ending.Failed}, by name. */
    static final String FAILED = "com.botmaker.bot.calls.Ending$Failed";

    private RunEnd() {}

    /** Says how {@code main} ended once it throws, keeping any handler the JVM had for its other threads. */
    static void install() {
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, thrown) -> {
            if (!"main".equals(thread.getName())) {
                if (before != null) before.uncaughtException(thread, thrown);
                else said(thread, thrown);
                return;
            }
            String words = words(thrown);
            if (FAILED.equals(thrown.getClass().getName())) System.err.println("[BotMaker] the run failed: " + words);
            else said(thread, thrown);
            String file = System.getProperty(PROPERTY);
            if (file != null && !file.isBlank()) {
                try {
                    Files.writeString(Path.of(file), words, StandardCharsets.UTF_8);
                } catch (IOException | RuntimeException e) {
                    System.err.println("[BotMaker] its caller is told only that it failed: " + e);
                }
            }
        });
    }

    /** The words a run that threw {@code thrown} ended with: {@code Ending.fail}'s, else the exception's. */
    static String words(Throwable thrown) {
        String message = thrown.getMessage();
        if (FAILED.equals(thrown.getClass().getName())) return message == null ? "" : message;
        String type = thrown.getClass().getSimpleName();
        return message == null || message.isBlank() ? type : type + ": " + message;
    }

    /** What the JVM prints for an exception no handler took. */
    private static void said(Thread thread, Throwable thrown) {
        System.err.print("Exception in thread \"" + thread.getName() + "\" ");
        thrown.printStackTrace(System.err);
    }
}
