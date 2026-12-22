// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.secrets.Secret;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.plugin.api.value.ComponentType;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.SimpleName;

import java.lang.reflect.Executable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Whether a value may hold a {@link Secret}, which never leaves this PC: neither its name nor an editor of it is shown
 * on a phone.
 *
 * <p>Read off the type whole, the bot's own records and the calls a plugin writes included, since a record that holds a
 * secret looks like any other from the outside.
 */
public final class Secrets {

    private Secrets() {
    }

    /** Whether a {@link Secret} is anywhere in {@code type}. */
    public static boolean in(Type type, BotRecords records, ValueGrammar grammar) {
        return in(type, records, grammar, new HashSet<>());
    }

    /** Whether {@code value}, as it is written, names {@link Secret}. */
    public static boolean named(ASTNode value) {
        boolean[] named = {false};
        value.accept(new ASTVisitor() {
            @Override
            public boolean visit(SimpleName name) {
                named[0] |= name.getIdentifier().equals(Secret.class.getSimpleName());
                return !named[0];
            }
        });
        return named[0];
    }

    /** {@code seen} cuts a type met again inside itself. */
    private static boolean in(Type type, BotRecords records, ValueGrammar grammar, Set<Type> seen) {
        if (type == null || !seen.add(type)) return false;
        return switch (type) {
            case ValueTypes.BotClass declared -> any(declared.arguments(), records, grammar, seen)
                    || any(records.componentsOf(declared).stream().map(BotRecords.Component::form).toList(),
                            records, grammar, seen);
            // As the source writes it, qualified or not: a type that did not load is judged by its last word.
            case ValueTypes.Unknown unknown -> unknown.written().matches("(.*\\W)?" + Secret.class.getSimpleName()
                    + "(\\W.*)?");
            case ParameterizedType parameterized -> in(parameterized.getRawType(), records, grammar, seen)
                    || any(List.of(parameterized.getActualTypeArguments()), records, grammar, seen);
            case GenericArrayType array -> in(array.getGenericComponentType(), records, grammar, seen);
            case Class<?> plain when plain.isArray() -> in(plain.getComponentType(), records, grammar, seen);
            // By name: a plugin's loader may hold a copy of its own.
            case Class<?> plain -> plain.getName().equals(Secret.class.getName())
                    || grammar.components(plain).stream().anyMatch(call -> any(parts(call), records, grammar, seen));
            default -> false;
        };
    }

    private static boolean any(List<? extends Type> types, BotRecords records, ValueGrammar grammar, Set<Type> seen) {
        return types.stream().anyMatch(each -> in(each, records, grammar, seen));
    }

    /**
     * What {@code call} is written with: its parts, and its factory's parameters as declared, where a list says what it
     * is a list of. One that cannot be asked counts as a secret's.
     */
    private static List<Type> parts(ComponentType<?> call) {
        try {
            List<Type> parts = new ArrayList<>(call.componentTypes());
            Executable factory = call.factory();
            if (factory != null) parts.addAll(List.of(factory.getGenericParameterTypes()));
            return parts;
        } catch (RuntimeException | LinkageError unread) {
            return List.of(Secret.class);
        }
    }
}
