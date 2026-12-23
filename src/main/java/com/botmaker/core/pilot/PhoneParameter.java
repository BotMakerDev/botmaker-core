// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.pilot;

import com.botmaker.bot.params.ParamKey;
import com.botmaker.bot.secrets.Secret;
import com.botmaker.core.project.params.ParamDeclaration;
import com.botmaker.core.project.params.Secrets;
import com.botmaker.core.project.params.SharedGroups;
import com.botmaker.core.run.AskAnswers;
import com.botmaker.java.grammar.BotAnnotation;
import com.botmaker.java.grammar.ImportNodes;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.JdkLiterals;
import com.botmaker.java.grammar.TypeShape;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.plugin.api.ask.Answer;
import com.botmaker.plugin.api.ask.Question;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldAccess;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.SimpleName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What a phone is shown of one parameter (plan {@code 2026-12-22-botmaker-phone-app.md} phase 4): a control and its
 * value as a person reads it. It is only ever read off a {@link ParamDeclaration} and never written from: what a phone
 * types goes through {@link #value}, which gives a value of the declaration's own type or refuses.
 *
 * @param key         its id
 * @param group       its group class, its category
 * @param name        its method's name
 * @param description what its author says of it; blank when nothing
 * @param control     how it is asked
 * @param choices     what a {@link Control#CHOICE} offers; else empty
 * @param typed       its value as a person types it; empty when no line of text says it
 * @param words       what a phone says of its value where {@code typed} says nothing; empty when a few words would not say
 *                    all of it, and whenever {@code java} is blank
 * @param java        its value's Java, for an app that does not know {@code words}; blank when a secret is in it, when
 *                    its type did not load, or when it reads as none
 * @param changed     whether the user gave it a value, so it no longer follows its author's
 */
public record PhoneParameter(ParamKey key, String group, String name, String description, Control control,
                             List<String> choices, Optional<String> typed, Optional<String> words, String java,
                             boolean changed) {

    /**
     * How a parameter is asked: {@link AskAnswers#drawnAs}'s kinds, the one a phone sees drawn, and the two no client
     * but this PC's changes.
     */
    public enum Control {
        TEXT("text", "Text"),
        WHOLE("whole", "Whole number"),
        NUMBER("number", "Number"),
        YES_NO("yes-no", "Yes or no"),
        CHOICE("choice", "One choice"),
        /** A secret, named in the bot and kept by this PC: neither its name nor its value leaves. */
        SECRET("secret", "Secret"),
        /** A value only this PC's own editors change. */
        PC_ONLY("pc-only", "Set on the PC"),
        /** A value its own editor changes, drawn by this PC and shown to the phone as pictures. */
        PICKER("picker", "Its own editor"),
        UNKNOWN("", "Other");

        private final String id;
        private final String displayName;

        Control(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }

        /** The stable id, what a wire carries. */
        public String id() {
            return id;
        }

        public String displayName() {
            return displayName;
        }

        /** The control with this id, or {@link #UNKNOWN}. */
        public static Control fromId(String id) {
            for (Control control : values()) {
                if (control.id.equals(id)) return control;
            }
            return UNKNOWN;
        }
    }

    public PhoneParameter {
        choices = List.copyOf(choices);
    }

    /**
     * Every parameter of {@code bot} with its value as it is kept now, in file order.
     *
     * @param pickers whether this PC can draw a parameter's own editor for a phone
     */
    public static List<PhoneParameter> of(SharedGroups.Bot bot, boolean pickers) {
        List<PhoneParameter> out = new ArrayList<>();
        for (SharedGroups.Member member : SharedGroups.all(bot)) {
            out.add(of(member, bot.shapes().get(member.declared().key()), pickers));
        }
        return out;
    }

    private static PhoneParameter of(SharedGroups.Member member, TypeShape shape, boolean pickers) {
        ParamDeclaration declared = member.declared();
        Control control = control(shape, member.value(), pickers);
        Optional<String> typed = switch (control) {
            case CHOICE -> constant(member.value())
                    .filter(name -> shape instanceof TypeShape.OfEnum of && of.constants().contains(name));
            case TEXT, WHOLE, NUMBER, YES_NO -> plain(shape, member.java()).startTyped();
            case SECRET, PC_ONLY, PICKER, UNKNOWN -> Optional.empty();
        };
        List<String> choices = shape instanceof TypeShape.OfEnum of ? List.copyOf(of.constants()) : List.of();
        boolean tellable = tellable(shape, member.value());
        return new PhoneParameter(declared.key(), declared.group().simpleName(), declared.name(), description(declared),
                control, choices, typed, tellable && typed.isEmpty() ? ValueWords.of(member.value()) : Optional.empty(),
                tellable ? member.java().orElse("") : "", member.body().isPresent());
    }

    /**
     * Whether a value may be shown as it is written: its type loaded, and neither the type nor the value has a
     * {@link Secret} anywhere in it, whose name stays on this PC.
     */
    static boolean tellable(TypeShape shape, Expression value) {
        return shape != null && value != null && !holdsSecret(shape) && !Secrets.named(value);
    }

    private static boolean holdsSecret(TypeShape shape) {
        return switch (shape) {
            case TypeShape.Named named -> named.name().equals(Secret.class.getName());
            case TypeShape.OfEnum ignored -> false;
            case TypeShape.OfCall call -> call.name().equals(Secret.class.getName())
                    || call.parts().stream().map(TypeShape.Part::shape).anyMatch(PhoneParameter::holdsSecret);
            case TypeShape.Generic generic -> holdsSecret(generic.raw())
                    || generic.arguments().stream().anyMatch(PhoneParameter::holdsSecret);
            case TypeShape.ArrayOf array -> holdsSecret(array.component());
        };
    }

    /**
     * The value {@code typed} gives a parameter of {@code shape}; empty when it is not one, or the type is one no
     * line of text gives.
     */
    public static Optional<JavaValue> value(TypeShape shape, String typed) {
        if (typed == null) return Optional.empty();
        return switch (control(shape)) {
            case CHOICE -> shape instanceof TypeShape.OfEnum of && of.constants().contains(typed)
                    ? Optional.of(constantOf(of, typed)) : Optional.empty();
            // As typed: an empty text is a text here, though it answers no question, and a separator keeps its spaces.
            case TEXT -> literal(shape, typed);
            case WHOLE, NUMBER, YES_NO -> read(shape, typed);
            case SECRET, PC_ONLY, PICKER, UNKNOWN -> Optional.empty();
        };
    }

    /** What a person typed, read as an answer to a run's question of the same type is. */
    private static Optional<JavaValue> read(TypeShape shape, String typed) {
        return plain(shape, Optional.empty()).typed(typed).map(Answer::wire).flatMap(JdkLiterals::readAny)
                .flatMap(value -> literal(shape, value));
    }

    /** {@code value} as a literal node of the type of {@code shape}; empty when it is none of it. */
    private static Optional<JavaValue> literal(TypeShape shape, Object value) {
        return JdkLiterals.named(nameOf(shape))
                .flatMap(type -> JdkLiterals.node(JavaLevel.LATEST.newAst(), type, value))
                .map(node -> JavaValue.built(node, List.of()));
    }

    /** How a parameter that has {@code value} is asked. Nothing with a secret anywhere in it is ever drawn for a phone. */
    static Control control(TypeShape shape, Expression value, boolean pickers) {
        Control control = control(shape);
        return control == Control.PC_ONLY && pickers && tellable(shape, value) ? Control.PICKER : control;
    }

    private static Control control(TypeShape shape) {
        if (shape instanceof TypeShape.OfEnum) return Control.CHOICE;
        if (nameOf(shape).equals(Secret.class.getName())) return Control.SECRET;
        return AskAnswers.drawnAs(plain(shape, Optional.empty())).map(Control::fromId).orElse(Control.PC_ONLY);
    }

    private static Question plain(TypeShape shape, Optional<String> java) {
        return Question.value("", nameOf(shape), java);
    }

    /** The binary name of a type that is one name; blank for one made of others, or unread. */
    private static String nameOf(TypeShape shape) {
        return switch (shape) {
            case TypeShape.Named named -> named.name();
            case TypeShape.OfCall call -> call.name();
            case null, default -> "";
        };
    }

    private static JavaValue constantOf(TypeShape.OfEnum type, String constant) {
        AST ast = JavaLevel.LATEST.newAst();
        String simple = type.name().substring(Math.max(type.name().lastIndexOf('.'), type.name().lastIndexOf('$')) + 1);
        List<Name> imports = ImportNodes.named(ast, type.name()).stream().toList();
        return JavaValue.built(ast.newQualifiedName(ast.newSimpleName(simple), ast.newSimpleName(constant)), imports);
    }

    /** The constant {@code value} names, {@code FAST} of {@code Mode.FAST}; empty when it is no name. */
    private static Optional<String> constant(Expression value) {
        return switch (value) {
            case SimpleName name -> Optional.of(name.getIdentifier());
            case QualifiedName name -> Optional.of(name.getName().getIdentifier());
            case FieldAccess access -> Optional.of(access.getName().getIdentifier());
            case null, default -> Optional.empty();
        };
    }

    private static String description(ParamDeclaration declared) {
        Annotation shown = BotAnnotation.PARAM_SHOWN.on(declared.method());
        if (shown == null) return "";
        Map<String, Object> members = BotAnnotation.PARAM_SHOWN.members(shown);
        return members.get("description") instanceof String text ? text : "";
    }
}
