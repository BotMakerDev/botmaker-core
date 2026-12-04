// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.run.variant;

import com.botmaker.bot.params.Param;
import com.botmaker.bot.params.ParamKey;
import com.botmaker.core.project.params.BotMarks;
import com.botmaker.core.project.params.GroupName;
import com.botmaker.core.project.params.ParamDeclaration;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.annotation.AnnotationFormatError;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The bot's groups only a run writes, its facts (spec {@code 2026-12-04-params-variants-design.md} § Facts), each with
 * the parameters it is keyed by: read off the base's compiled classes, so a plugin's group annotation says, by its
 * {@link Param.WrittenByRun} and {@link Param.KeyedBy} marks, what the core cannot name. A group's own
 * {@code @Param.KeyedBy} wins over its annotation's.
 *
 * <p>Classes are loaded, never initialised, in a loader of their own over the base's classpath, closed after the read;
 * marks are compared by name, as they come from the bot's copy of bot-api.
 */
final class FactGroups {

    private static final String WRITTEN_BY_RUN = Param.WrittenByRun.class.getName();
    private static final String KEYED_BY = Param.KeyedBy.class.getName();

    private FactGroups() {}

    /**
     * Each facts group of {@code declared} to the parameters, none of them facts, whose type its
     * {@code @Param.KeyedBy} names.
     *
     * @throws IOException when the base's classpath cannot be opened
     */
    static Map<GroupName, List<ParamKey>> of(List<String> classpath, BotMarks.Declared declared) throws IOException {
        Set<GroupName> groups = new LinkedHashSet<>();
        for (ParamDeclaration each : declared.parameters()) groups.add(each.group());
        try (URLClassLoader loader = new URLClassLoader(urls(classpath), ClassLoader.getPlatformClassLoader())) {
            Map<GroupName, Set<String>> keyedBy = new LinkedHashMap<>();
            for (GroupName group : groups) {
                try {
                    load(group, loader).flatMap(FactGroups::keyedBy).ifPresent(types -> keyedBy.put(group, types));
                } catch (RuntimeException | AnnotationFormatError | LinkageError unread) {
                    // A group whose marks do not read is no facts group: its values are its declaration's.
                }
            }
            Map<GroupName, List<ParamKey>> out = new LinkedHashMap<>();
            keyedBy.forEach((group, types) -> {
                List<ParamKey> keys = new ArrayList<>();
                for (ParamDeclaration each : declared.parameters()) {
                    if (keyedBy.containsKey(each.group())) continue;
                    if (returned(each, loader).filter(types::contains).isPresent()) keys.add(each.key());
                }
                out.put(group, List.copyOf(keys));
            });
            return out;
        }
    }

    /** The types a facts group is keyed by; empty when {@code group} is not one. */
    private static Optional<Set<String>> keyedBy(Class<?> group) {
        Annotation facts = null;
        for (Annotation each : group.getAnnotations()) {
            if (marked(each.annotationType(), WRITTEN_BY_RUN) != null) facts = each;
        }
        if (facts == null) return Optional.empty();
        Annotation own = marked(group, KEYED_BY);
        Annotation keyed = own != null ? own : marked(facts.annotationType(), KEYED_BY);
        Set<String> types = new LinkedHashSet<>();
        if (keyed != null) {
            try {
                Method value = keyed.annotationType().getMethod("value");
                for (Class<?> type : (Class<?>[]) value.invoke(keyed)) types.add(type.getName());
            } catch (ReflectiveOperationException | ClassCastException | TypeNotPresentException unread) {
                // A key that cannot be read files the facts under default, as a group keyed by nothing.
            }
        }
        return Optional.of(types);
    }

    /** {@code element}'s annotation of the class named {@code name}, or null. */
    private static Annotation marked(Class<?> element, String name) {
        for (Annotation each : element.getAnnotations()) {
            if (each.annotationType().getName().equals(name)) return each;
        }
        return null;
    }

    /** The binary name of what {@code parameter} returns; empty when it does not load. */
    private static Optional<String> returned(ParamDeclaration parameter, ClassLoader loader) {
        return load(parameter.group(), loader).flatMap(group -> {
            try {
                return Optional.of(group.getDeclaredMethod(parameter.name()).getReturnType().getName());
            } catch (NoSuchMethodException | LinkageError gone) {
                return Optional.empty();
            }
        });
    }

    /** A group is a top-level class, so its canonical name is its binary name. */
    private static Optional<Class<?>> load(GroupName group, ClassLoader loader) {
        try {
            return Optional.of(Class.forName(group.canonical(), false, loader));
        } catch (ClassNotFoundException | LinkageError gone) {
            return Optional.empty();
        }
    }

    private static URL[] urls(List<String> classpath) throws MalformedURLException {
        URL[] urls = new URL[classpath.size()];
        for (int i = 0; i < urls.length; i++) urls[i] = Path.of(classpath.get(i)).toUri().toURL();
        return urls;
    }
}
