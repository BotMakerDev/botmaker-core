// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.Coordinate;
import com.botmaker.bot.params.Facts;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.run.locks.ScopeKey;
import com.botmaker.core.run.locks.TakenLock;
import com.botmaker.core.run.values.FactScope;
import com.botmaker.core.run.values.ScopeHash;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.annotation.AnnotationFormatError;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The bot's groups of facts and where a run keeps each (spec {@code 2026-12-04-params-variants-design.md} § Worlds,
 * locks and fact scopes): a group is facts when it carries bot-api's {@link Facts}, whose {@code scope} names the key
 * types its facts are filed by. A fact is the bot's, whatever its plugins (2026-12-05, the user's call).
 *
 * <p>Classes are loaded, never initialised, in a loader of their own over the base's classpath, closed after the read:
 * the bot's copy of {@link Facts} is not the core's class, so it is read by name.
 */
final class FactGroups {

    private static final String FACTS = Facts.class.getName();

    private FactGroups() {}

    /**
     * A facts group: the key types its scope names, by binary name, and who owns its declaration.
     *
     * @param keys  the key types beside the run's own scope parts
     * @param owner the coordinate owning the group's parameters' ids
     */
    record Group(Set<String> keys, Coordinate owner) {

        Group {
            keys = Set.copyOf(keys);
        }
    }

    /**
     * Each facts group of {@code declared}.
     *
     * @throws IOException when the base's classpath cannot be opened
     */
    static Map<GroupName, Group> of(List<String> classpath, BotMarks.Declared declared) throws IOException {
        Map<GroupName, Coordinate> owners = new LinkedHashMap<>();
        for (ParamDeclaration each : declared.parameters()) owners.putIfAbsent(each.group(), each.key().owner());
        Map<GroupName, Group> out = new LinkedHashMap<>();
        if (owners.isEmpty()) return out;
        try (URLClassLoader loader = new URLClassLoader(urls(classpath), ClassLoader.getPlatformClassLoader())) {
            owners.forEach((group, owner) -> {
                try {
                    load(group, loader).flatMap(FactGroups::keys)
                            .ifPresent(keys -> out.put(group, new Group(keys, owner)));
                } catch (RuntimeException | AnnotationFormatError | LinkageError unread) {
                    // A group whose marks do not read is no facts group: nothing of it is kept.
                }
            });
        }
        return out;
    }

    /**
     * The key types a group's {@link Facts} names; empty when it carries none, or when its scope cannot be read (a key
     * type missing from the classpath): filed without that key, one account's facts would reach another's.
     */
    private static Optional<Set<String>> keys(Class<?> group) {
        for (Annotation each : group.getAnnotations()) {
            if (!each.annotationType().getName().equals(FACTS)) continue;
            Set<String> types = new LinkedHashSet<>();
            try {
                Method scope = each.annotationType().getMethod("scope");
                for (Class<?> type : (Class<?>[]) scope.invoke(each)) types.add(type.getName());
            } catch (ReflectiveOperationException | ClassCastException | TypeNotPresentException unread) {
                return Optional.empty();
            }
            return Optional.of(types);
        }
        return Optional.empty();
    }

    /**
     * Where a run whose filled scope is {@code run} keeps each group's facts: the run's scope parts on an axis and its
     * keys the group names, hashed; owned when those parts hold every part of a lock of {@code held} of capacity one,
     * else shared. A key the group names that the run lacks is left out of its scope.
     *
     * @param held the locks the run holds now; none for a run that takes none
     */
    static Map<GroupName, FactScope> scopes(Map<GroupName, Group> groups, ScopeKey run, List<TakenLock> held,
                                            ScopeHash hash) {
        Map<GroupName, FactScope> out = new LinkedHashMap<>();
        groups.forEach((group, facts) -> {
            ScopeKey scope = new ScopeKey(run.parts().stream()
                    .filter(part -> !ScopeKey.KEY.equals(part.axisType()) || facts.keys().contains(part.axis()))
                    .toList());
            out.put(group, new FactScope(facts.owner(), hash.of(scope), owned(scope, held)));
        });
        return out;
    }

    /** Whether {@code scope} holds every part of a lock of capacity one: its one writer is the run holding it. */
    private static boolean owned(ScopeKey scope, List<TakenLock> locks) {
        for (TakenLock lock : locks) {
            if (lock.capacity() == 1 && scope.parts().containsAll(lock.scope().parts())) return true;
        }
        return false;
    }

    /** A group is a top-level class, so its canonical name is its binary name. */
    static Optional<Class<?>> load(GroupName group, ClassLoader loader) {
        try {
            return Optional.of(Class.forName(group.canonical(), false, loader));
        } catch (ClassNotFoundException | LinkageError gone) {
            return Optional.empty();
        }
    }

    static URL[] urls(List<String> classpath) throws MalformedURLException {
        URL[] urls = new URL[classpath.size()];
        for (int i = 0; i < urls.length; i++) urls[i] = Path.of(classpath.get(i)).toUri().toURL();
        return urls;
    }
}
