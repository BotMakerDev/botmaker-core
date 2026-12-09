// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.calls;

import com.botmaker.bot.calls.CalledBot;
import com.botmaker.java.edit.BotsWriter;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The name of a call link, {@code botmaker.call.<NAME>}, which is its {@code Bots} constant too (spec
 * {@code 2026-12-09-called-bot-copies-design.md}): a bot's first copy is its artifactId upper-snaked, each further copy
 * adds its version ({@code _0_2_0}), or {@code _DEV} for a {@code -SNAPSHOT}.
 */
public final class LinkNames {

    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    private LinkNames() {}

    /** {@code bot}'s artifactId upper-snaked: {@code botmaker-google-sign-in} is {@code BOTMAKER_GOOGLE_SIGN_IN}. */
    public static String base(CalledBot bot) {
        return BotsWriter.constantName(bot.artifactId());
    }

    /** The name {@code bot} takes beside {@code existing}: its base for a first copy, else the base and its version. */
    public static String next(CalledBot bot, List<CalledBots.Link> existing) {
        Set<String> taken = existing.stream().map(CalledBots.Link::name).collect(Collectors.toSet());
        String base = base(bot);
        boolean first = existing.stream().noneMatch(link -> link.bot().coordinate().equals(bot.coordinate()));
        if (first && !taken.contains(base)) return base;
        String name = base + "_" + suffix(bot.version());
        String tried = name;
        for (int n = 2; taken.contains(tried); n++) tried = name + "_" + n;
        return tried;
    }

    /** Whether {@code name} may name a link: UPPER_SNAKE, a letter first. */
    public static boolean valid(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    private static String suffix(String version) {
        if (version.endsWith("-SNAPSHOT")) return "DEV";
        return version.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_");
    }
}
