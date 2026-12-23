// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import org.eclipse.jdt.core.dom.BooleanLiteral;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NumberLiteral;
import org.eclipse.jdt.core.dom.PrefixExpression;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.StringLiteral;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * A value as a person says it, for a phone's list, where its Java would say nothing to the bot's user. Only what is
 * whole in its words is said: a constant, a text, a number, what is made from one text, and a list of those.
 */
final class ValueWords {

    private static final Set<String> LISTS = Set.of("List", "Set");

    private ValueWords() {}

    /** Empty when words would leave some of {@code value} out, or when there is none. */
    static Optional<String> of(Expression value) {
        return switch (value) {
            case null -> Optional.empty();
            case StringLiteral text -> Optional.of(text.getLiteralValue()).filter(words -> !words.isBlank());
            case BooleanLiteral answer -> Optional.of(answer.booleanValue() ? "Yes" : "No");
            case NumberLiteral number -> number(number);
            case PrefixExpression signed when signed.getOperator() == PrefixExpression.Operator.MINUS
                    && signed.getOperand() instanceof NumberLiteral number -> number(number).map(words -> "-" + words);
            case Name name -> constant(last(name));
            case MethodInvocation call when call.getExpression() instanceof Name type
                    && Character.isUpperCase(last(type).charAt(0)) ->
                    call.getName().getIdentifier().equals("of") && LISTS.contains(last(type))
                            ? list(call.arguments()) : oneText(call.arguments());
            case ClassInstanceCreation made when made.getExpression() == null
                    && made.getAnonymousClassDeclaration() == null -> oneText(made.arguments());
            default -> Optional.empty();
        };
    }

    private static Optional<String> number(NumberLiteral number) {
        String digits = number.getToken().replace("_", "").replaceFirst("[lLfFdD]$", "");
        return Optional.of(digits).filter(words -> words.matches("\\d+(\\.\\d+)?"));
    }

    /** As {@code Ask.label} says one of the bot's constants. */
    private static Optional<String> constant(String name) {
        if (!name.equals(name.toUpperCase(Locale.ROOT))) return Optional.empty();
        String words = name.replace('_', ' ').strip().toLowerCase(Locale.ROOT);
        return words.isEmpty() ? Optional.empty()
                : Optional.of(words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1));
    }

    private static Optional<String> oneText(List<?> arguments) {
        return arguments.size() == 1 && arguments.getFirst() instanceof StringLiteral text ? of(text) : Optional.empty();
    }

    private static Optional<String> list(List<?> elements) {
        List<String> said = new ArrayList<>();
        for (Object element : elements) {
            Optional<String> words = of((Expression) element);
            if (words.isEmpty()) return Optional.empty();
            said.add(words.get());
        }
        return Optional.of(said.isEmpty() ? "None" : String.join(", ", said));
    }

    /** The name itself, without the package or the type before it. */
    private static String last(Name name) {
        return name instanceof QualifiedName qualified ? qualified.getName().getIdentifier()
                : name.getFullyQualifiedName();
    }
}
