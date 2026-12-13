// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.plugin;

import com.botmaker.java.grammar.BotNames;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.grammar.SourceNode;
import com.botmaker.java.grammar.ValueGrammar;
import com.botmaker.java.grammar.chains.ChainReader;
import com.botmaker.java.grammar.chains.ChainWriter;
import com.botmaker.core.project.managed.ManagedConstants;
import com.botmaker.core.project.params.JavaParameter;
import com.botmaker.plugin.api.value.Expr;
import org.eclipse.jdt.core.dom.QualifiedName;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A value read and written through the grammar <em>and</em> the bot's managed constants — the one
 * rule a slot in the source (Studio's {@code HostSlotContext}, {@code HostSlotRun}) and a value with no call site
 * behind it ({@link HostValueContext}: a Parameters row, a plugin's managed value) both follow.
 *
 * <p>{@code Pictures.ORE} reads as the picture it holds, and a picture equal to one of the constants is
 * written as the constant. The constants are asked for through a supplier so a source the grammar reads on
 * its own never costs a scan.
 */
public final class ConstantValues {

    private ConstantValues() {}

    /** No constants: a context with no project behind it. */
    public static final Supplier<List<ManagedConstants.Constant>> NONE = List::of;

    /** {@code node} as a {@code form}, with a constant reference read as the constant's value. */
    public static Optional<Object> read(ValueGrammar grammar, Supplier<List<ManagedConstants.Constant>> constants,
                                        Type form, SourceNode node) {
        if (node == null || node.node() == null) return Optional.empty();
        ManagedConstants.Lookup lookup = lookup(grammar, constants);
        Optional<Object> read = grammar.read(form, node, lookup);
        // A constant reference is only ever written Owner.FIELD, qualified or not.
        if (read.isPresent() || !(node.node() instanceof QualifiedName name)) return read;
        return lookup.read(name);
    }

    /** {@link #read(ValueGrammar, Supplier, Type, SourceNode)} over stored text, parsed once. */
    public static Optional<Object> read(ValueGrammar grammar, Supplier<List<ManagedConstants.Constant>> constants,
                                        Type form, String source) {
        return SourceNode.parse(source).flatMap(node -> read(grammar, constants, form, node));
    }

    /** {@code value} as the constant holding it when the bot has one, and written out otherwise. */
    public static Optional<JavaValue> write(ValueGrammar grammar,
                                            Supplier<List<ManagedConstants.Constant>> constants,
                                            Type form, Object value) {
        return write(grammar, constants, form, value, null);
    }

    /**
     * {@link #write(ValueGrammar, Supplier, Type, Object)} as an edit of {@code old}, the tree the value replaces, when
     * there is one: a woven value's chain is diffed against it, so the author's comments and line breaks stay
     * (2026-12-11).
     */
    public static Optional<JavaValue> write(ValueGrammar grammar,
                                            Supplier<List<ManagedConstants.Constant>> constants,
                                            Type form, Object value, SourceNode old) {
        ManagedConstants.Lookup lookup = lookup(grammar, constants);
        return lookup.spell(value).or(() -> grammar.rewrite(form, value, old, lookup));
    }

    /**
     * {@code node} as a plugin's expression of {@code type}: its calls, the constants and parameters it names, its kept
     * parts (plan {@code 2026-12-13-plugin-expressions.md}); empty with no node.
     */
    public static <T> Optional<Expr<T>> expression(ValueGrammar grammar, BotNames names, Class<T> type,
                                                   SourceNode node) {
        if (node == null || node.node() == null) return Optional.empty();
        return grammar.expression(type, node, names);
    }

    /** {@code edited} written as an edit of {@code old}, only its changed calls rewritten; whole with no old tree. */
    public static Optional<JavaValue> write(ValueGrammar grammar, BotNames names, Expr<?> edited, SourceNode old) {
        if (edited == null) return Optional.empty();
        return grammar.write(edited, old, names);
    }

    /** The bot's constants and, with {@code parameters}, its parameters too, as the names an expression reads. */
    public static BotNames names(ValueGrammar grammar, Supplier<List<ManagedConstants.Constant>> constants,
                                 Supplier<List<JavaParameter>> parameters) {
        return BotExprs.names(lookup(grammar, constants), parameters == null ? List.of() : parameters.get());
    }

    /**
     * The refusal of {@code set(Object)} for a value its calls build ({@code Do}, {@code Tree}): the object forgets the
     * calls, constants and comments the bot wrote, so an editor edits it through {@code expression} and
     * {@code set(Expr)}. Empty for any other value.
     */
    public static Optional<String> chained(Object value) {
        if (value == null || !ChainReader.chainType(value.getClass())) return Optional.empty();
        String shown = value.getClass().getSimpleName();
        return Optional.of("A " + shown + " is built by its calls: edit it through expression(" + shown
                + ".class) and set(Expr), not set(Object). The field keeps what it had.");
    }

    /**
     * What a context answers when {@link #write} wrote nothing for {@code value} — {@code ValueContext.write}'s
     * refusal, and the status line {@code set} shows. The grammar answers only "no expression", so the sentence
     * names both causes it can stand for: a value that does not fit the field's type ({@code "x"} for an
     * {@code int}, a list holding the wrong element) and one whose class no loaded plugin writes.
     */
    public static String refusal(ValueGrammar grammar, Type form, Object value) {
        if (value == null) return "There is no value to write; the field keeps what it had.";
        Optional<String> chainless = ChainWriter.chainless(value);
        if (chainless.isPresent()) return chainless.get() + " The field keeps what it had.";
        Class<?> kind = value.getClass();
        String shown = kind.getSimpleName().isEmpty() ? kind.getName() : kind.getSimpleName();
        String field = HostValueContext.typeRef(form, grammar).displayName();
        return "BotMaker could not write that value (" + shown + ")"
                + (field.isBlank() ? "" : " as " + field)
                + ": it does not fit the field, or no loaded plugin says how to write it. The field keeps what it had.";
    }

    /** The last lookup built, with what it was built from. */
    private record Built(List<ManagedConstants.Constant> constants, ValueGrammar grammar,
                         ManagedConstants.Lookup lookup) {}

    private static volatile Built last;

    /**
     * A lookup over {@code constants}, the last one again while the bot's constants are equal and the grammar the same
     * (2026-11-21). A lookup reads and spells each constant once and keeps it, so a new one for each of a run of writes
     * spelled every constant of the bot again for each: most of the Screens map's ⋯ ▸ <i>Tidy</i>, 63 setup writes
     * that change no constant.
     */
    private static ManagedConstants.Lookup lookup(ValueGrammar grammar,
                                                  Supplier<List<ManagedConstants.Constant>> constants) {
        List<ManagedConstants.Constant> now = constants == null ? List.of() : constants.get();
        Built seen = last;
        if (seen != null && seen.grammar() == grammar && seen.constants().equals(now)) return seen.lookup();
        ManagedConstants.Lookup lookup = new ManagedConstants.Lookup(now, grammar);
        last = new Built(List.copyOf(now), grammar, lookup);
        return lookup;
    }
}
