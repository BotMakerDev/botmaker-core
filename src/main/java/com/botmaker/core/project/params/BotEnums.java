// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.core.project.ProjectConfig;
import com.botmaker.core.project.ProjectFile;
import com.botmaker.core.project.ProjectState;
import com.botmaker.core.project.ProjectWrites;
import com.botmaker.core.project.managed.ManagedConstants;
import com.botmaker.core.project.managed.ManagedHolders;
import com.botmaker.java.grammar.BotNames;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceParser;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.Modifier;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The bot's own enums in {@code params/bot/}: the choices a parameter of the bot's own takes, such as GoogleSignIn's
 * {@code TwoStepWay} for {@code List<TwoStepWay> twoStepWays()} (2026-12-12). No plugin declares them, so a value
 * holding one is read through the host's stand-in of the enum ({@code EnumStandIns}) and written by it.
 */
public final class BotEnums {

    private BotEnums() {}

    /**
     * Creates {@code params/bot/<name>.java}, {@code public enum <name> { A, B }}, known to the editor at once; answers
     * the file.
     *
     * @throws IllegalArgumentException with a sentence saying why nothing was written
     */
    public static Path add(ProjectConfig config, ProjectState state, String name, List<String> constants) {
        String called = name == null ? "" : name.strip();
        if (!javaName(called)) throw new IllegalArgumentException(called + " is no Java class name.");
        if (constants == null || constants.isEmpty()) {
            throw new IllegalArgumentException("An enum needs at least one constant.");
        }
        Set<String> seen = new HashSet<>();
        for (String constant : constants) {
            if (constant == null || !javaName(constant)) {
                throw new IllegalArgumentException(constant + " is no Java name for a constant.");
            }
            if (!seen.add(constant)) throw new IllegalArgumentException(constant + " is named twice.");
        }
        Path file = JavaParameters.ownGroupFile(config, called);
        if (Files.exists(file)) {
            throw new IllegalArgumentException("params/bot/ already has " + called + ".java.");
        }
        if (!ProjectWrites.create(config, file, source(config, called, constants), "Create " + called)) {
            throw new IllegalArgumentException(called + ".java could not be written.");
        }
        if (state != null && state.getFile(file).isEmpty()) {
            try {
                state.addFile(new ProjectFile(file, Files.readString(file)));
            } catch (IOException unreadable) {
                // Read from disk by the next walk instead.
            }
        }
        return file;
    }

    /** The source of the bot's own enum {@code name} of {@code constants}, in its params' {@code bot} package. */
    static String source(ProjectConfig config, String name, List<String> constants) {
        AST ast = JavaLevel.LATEST.newAst();
        EnumDeclaration type = ast.newEnumDeclaration();
        type.setName(ast.newSimpleName(name));
        type.setJavadoc(ManagedHolders.javadoc(ast, List.of(
                "Choices a parameter of this bot takes, one constant each.")));
        @SuppressWarnings("unchecked")
        List<Modifier> modifiers = type.modifiers();
        modifiers.add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
        @SuppressWarnings("unchecked")
        List<EnumConstantDeclaration> written = type.enumConstants();
        for (String constant : constants) {
            EnumConstantDeclaration declared = ast.newEnumConstantDeclaration();
            declared.setName(ast.newSimpleName(constant));
            written.add(declared);
        }
        return ManagedHolders.unit(ast, config.parametersPackage() + "." + JavaParameterSource.BOT, Set.of(), type);
    }

    /**
     * {@code text}, a value as a slot takes it, read as a parameter of {@code form} and spelled for its declaration's
     * body: a bot enum's constants ({@code List.of(TwoStepWay.TAP_YES)}) read through the bot's own names. Empty when
     * it does not read.
     */
    public static Optional<JavaValue> starting(ProjectConfig config, ProjectState state, Type form, String text,
                                               ValueGrammar grammar) {
        Optional<ValueTypes.BotClass> bot = botClass(form);
        if (bot.isEmpty()) return grammar.valueOf(form, text).flatMap(value -> grammar.spell(form, value));
        // Only a form of a bot class reads the bot's own constants, and only that class's: List.of(OtherWay.X) for a
        // List<TwoStepWay> is refused, not written as a body javac refuses.
        return grammar.valueOfAny(text, new ManagedConstants.Lookup(ManagedConstants.scan(config, state), grammar))
                .filter(value -> constantsOf(form, value, bot.get().qualifiedName()))
                .flatMap(value -> grammar.spell(spelling(form, value), value));
    }

    /**
     * Whether {@code text}, a parameter's body, holds {@code form}'s bot enum constants ({@code List.of(TwoStepWay
     * .SMS_CODE)} for a {@code List<TwoStepWay>}), read through the bot's own {@code names}: such a parameter is
     * set like any other, though the grammar knows no bot class.
     */
    public static boolean holds(Type form, String text, BotNames names, ValueGrammar grammar) {
        Optional<ValueTypes.BotClass> bot = botClass(form);
        return bot.isPresent() && !text.isBlank() && grammar.valueOfAny(text, names)
                .filter(value -> constantsOf(form, value, bot.get().qualifiedName())).isPresent();
    }

    /** The bot class {@code form} names, alone or as a {@code List}'s element: the forms {@link #spelling} handles. */
    private static Optional<ValueTypes.BotClass> botClass(Type form) {
        if (form instanceof ValueTypes.BotClass alone) return Optional.of(alone);
        if (form instanceof ParameterizedType list && list.getRawType() == List.class
                && ValueTypes.arguments(form).size() == 1
                && ValueTypes.arguments(form).getFirst() instanceof ValueTypes.BotClass element) {
            return Optional.of(element);
        }
        return Optional.empty();
    }

    /** Whether {@code value} is one constant of {@code enumName}, or a list of them, as {@code form} holds. */
    private static boolean constantsOf(Type form, Object value, String enumName) {
        if (form instanceof ValueTypes.BotClass) return value instanceof Enum<?> constant && of(constant, enumName);
        return value instanceof List<?> values
                && values.stream().allMatch(each -> each instanceof Enum<?> constant && of(constant, enumName));
    }

    private static boolean of(Enum<?> constant, String enumName) {
        return constant.getDeclaringClass().getName().equals(enumName);
    }

    /**
     * The type to spell {@code value} by, for a parameter declared as {@code form}: a bot class ({@code BotClass}),
     * alone or as a {@code List}, holding a bot enum's constants is spelled by the constants' stand-in class, which the
     * grammar writes as {@code TwoStepWay.TAP_YES}; any other form is its own.
     */
    public static Type spelling(Type form, Object value) {
        if (form instanceof ValueTypes.BotClass && value instanceof Enum<?> constant) {
            return constant.getDeclaringClass();
        }
        if (botClass(form).isPresent() && value instanceof List<?> values && !values.isEmpty()
                && values.getFirst() instanceof Enum<?> first) {
            return ValueTypes.listOf(first.getDeclaringClass());
        }
        return form;
    }

    /** Whether {@code file} declares an enum: a choice of the bot's in {@code params/bot/}, which is no group. */
    public static boolean isEnum(Path file) {
        try {
            CompilationUnit unit = SourceParser.parse(JavaLevel.LATEST, Files.readString(file));
            return unit.types().stream().anyMatch(type -> type instanceof EnumDeclaration);
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static boolean javaName(String name) {
        return SourceVersion.isIdentifier(name) && !SourceVersion.isKeyword(name);
    }
}
