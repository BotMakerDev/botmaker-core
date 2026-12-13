// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.core.project.managed.ManagedConstants;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.java.grammar.BotNames;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.grammar.expr.HostExpr;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.value.Expr;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.MethodReference;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.TypeLiteral;

import java.lang.reflect.Type;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The bot's own names as a plugin's {@link Expr} sees them (plan {@code 2026-12-13-plugin-expressions.md} phase 3):
 * its constants and its parameters and facts, each an {@code Expr} a picker offers and an editor passes as an
 * argument, so the bot keeps naming them; and the {@link BotNames} that reads a written {@code Farm::name} back as a
 * parameter.
 */
public final class BotExprs {

    private BotExprs() {}

    /** {@code constants}' names, knowing {@code parameters} too: a {@code Farm::name} naming one is a parameter. */
    public static BotNames names(ManagedConstants.Lookup constants, List<JavaParameter> parameters) {
        List<JavaParameter> groups = parameters == null ? List.of()
                : parameters.stream().filter(JavaParameter::group).toList();
        if (groups.isEmpty()) return constants;
        return new BotNames() {
            @Override
            public Optional<Object> named(QualifiedName written) {
                return constants.named(written);
            }

            @Override
            public Optional<Object> type(TypeLiteral written) {
                return constants.type(written);
            }

            @Override
            public boolean parameter(MethodReference written) {
                return written instanceof ExpressionMethodReference reference
                        // A group is written imported, by its simple name; a qualified owner is some other class.
                        && reference.getExpression() instanceof SimpleName owner
                        && groups.stream().anyMatch(p -> p.name().equals(reference.getName().getIdentifier())
                        && p.className().equals(owner.getIdentifier()));
            }

            @Override
            public Optional<JavaValue> spell(Object value) {
                return constants.spell(value);
            }
        };
    }

    /** The bot's constants whose value is a {@code type}, each labelled {@code Pictures.OK}, its import carried. */
    public static <T> List<Expr<T>> constants(Class<T> type, ManagedConstants.Lookup lookup) {
        if (type == null) return List.of();
        List<Expr<T>> out = new ArrayList<>();
        for (ManagedConstants.Constant constant : lookup.constants()) {
            constant(type, constant, lookup).ifPresent(out::add);
        }
        return List.copyOf(out);
    }

    /** {@code constant} as an expression naming it, labelled {@code Pictures.OK}; empty when it holds no {@code type}. */
    public static <T> Optional<Expr<T>> constant(Class<T> type, ManagedConstants.Constant constant,
                                                 ManagedConstants.Lookup lookup) {
        if (type == null || constant.isGroup()) return Optional.empty();
        Optional<Object> value = quietly(() -> constant.value(lookup.grammar(), lookup));
        if (value.filter(v -> box(type).isInstance(v)).isEmpty()) return Optional.empty();
        JavaValue reference = ManagedConstants.Lookup.reference(constant);
        String label = constant.simpleOwner() + "." + constant.field();
        return Optional.of(HostExpr.written(type, new HostExpr.Constant(label, reference.node(), reference.imports()),
                () -> value));
    }

    /**
     * The bot's parameters and facts of {@code type}, each {@code Farm::name} labelled {@code Farm › name}, its group's
     * import carried. Their values never cross: {@link Expr#value()} of one is {@link Expr.Unreadable}.
     */
    public static <T> List<Expr<T>> parameters(Class<T> type, BotIndex index, List<JavaParameter> parameters) {
        if (type == null || parameters == null) return List.of();
        Map<Path, String> packages = index == null ? Map.of() : index.read(units -> {
            Map<Path, String> found = new HashMap<>();
            units.forEach((file, unit) -> found.put(file, packageOf(unit)));
            return found;
        });
        List<Expr<T>> out = new ArrayList<>();
        for (JavaParameter parameter : parameters) {
            if (!parameter.group() || !fits(type, parameter.form())) continue;
            AST ast = JavaLevel.LATEST.newAst();
            ExpressionMethodReference reference = ast.newExpressionMethodReference();
            reference.setExpression(ast.newSimpleName(parameter.className()));
            reference.setName(ast.newSimpleName(parameter.name()));
            String pkg = packages.getOrDefault(parameter.file(), "");
            List<String> imports = pkg.isEmpty() ? List.of() : List.of(pkg + "." + parameter.className());
            out.add(HostExpr.written(type, new HostExpr.Parameter(parameter.className() + " › " + parameter.name(),
                    reference, imports), Optional::empty));
        }
        return List.copyOf(out);
    }

    private static boolean fits(Class<?> type, Type form) {
        Class<?> raw = switch (form) {
            case Class<?> cls -> cls;
            case ValueTypes.Parameterized parameterized -> parameterized.raw();
            case null, default -> null;
        };
        return raw != null && box(type).isAssignableFrom(box(raw));
    }

    private static String packageOf(CompilationUnit unit) {
        return unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName();
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == boolean.class) return Boolean.class;
        if (type == char.class) return Character.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        return Void.class;
    }

    private static Optional<Object> quietly(Supplier<Optional<Object>> read) {
        try {
            return read.get();
        } catch (RuntimeException | LinkageError unread) {
            return Optional.empty();
        }
    }
}
