// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.keys.Key;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.ParamDeclaration;

import java.io.IOException;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The bot's parameters whose type is a key (spec {@code 2026-12-04-params-variants-design.md} § Worlds, locks and fact
 * scopes): a type implementing bot-api's {@link Key}, read off the base's compiled classes as {@link FactGroups} reads
 * its marks, by name, in a loader of their own closed after the read. One parameter per key type, the first declared:
 * a second of the same type keys nothing. The first whose type is a {@link Key.Identity} is the run's identity too,
 * which a lock names by {@code Key.Identity}'s own name, whatever plugin or bot made the type.
 */
final class KeyTypes {

    private static final String KEY = Key.class.getName();
    /** The name a lock gives the run's identity, whichever type the bot holds it as. */
    static final String IDENTITY = Key.Identity.class.getName();

    private KeyTypes() {}

    /**
     * Each parameter of {@code declared} whose type is a key, to the key names it gives: its type's binary name, and
     * {@link #IDENTITY} for the first identity; in declaration order.
     *
     * @throws IOException when the base's classpath cannot be opened
     */
    static Map<ParamKey, List<String>> of(List<String> classpath, BotMarks.Declared declared) throws IOException {
        Map<ParamKey, List<String>> out = new LinkedHashMap<>();
        Set<String> named = new HashSet<>();
        try (URLClassLoader loader = new URLClassLoader(FactGroups.urls(classpath),
                ClassLoader.getPlatformClassLoader())) {
            Class<?> key;
            Class<?> identity;
            try {
                key = Class.forName(KEY, false, loader);
                identity = Class.forName(IDENTITY, false, loader);
            } catch (ClassNotFoundException | LinkageError none) {
                // A bot whose classpath has no bot-api of keys has none.
                return Map.of();
            }
            for (ParamDeclaration each : declared.parameters()) {
                Class<?> type = returned(each, loader);
                if (type == null || !key.isAssignableFrom(type) || type.isInterface()) continue;
                List<String> names = new ArrayList<>();
                if (named.add(type.getName())) names.add(type.getName());
                if (identity.isAssignableFrom(type) && named.add(IDENTITY)) names.add(IDENTITY);
                if (!names.isEmpty()) out.put(each.key(), List.copyOf(names));
            }
        }
        return out;
    }

    /** What {@code parameter} returns, or null when it does not load. */
    private static Class<?> returned(ParamDeclaration parameter, ClassLoader loader) {
        return FactGroups.load(parameter.group(), loader).map(group -> {
            try {
                return group.getDeclaredMethod(parameter.name()).getReturnType();
            } catch (NoSuchMethodException | LinkageError gone) {
                return null;
            }
        }).orElse(null);
    }
}
