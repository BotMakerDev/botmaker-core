// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot.picker;

import java.util.List;

/**
 * The program that draws a bot's parameters for a phone, found by {@link java.util.ServiceLoader} on this process's
 * classpath: the core draws nothing itself. With none there, no parameter is streamed.
 *
 * <p>Its main class reads a {@link PickerStart} from its input and joins by {@link PickerLink#join}. It says
 * {@link PickerMessage.Ready} once the bot is bound, or {@link PickerMessage.Refused} when it cannot be. It ends when
 * the link does, never before, having saved what was picked.
 */
public interface PickerProgram {

    String mainClass();

    /** The JVM's options it is started with. */
    List<String> options();
}
