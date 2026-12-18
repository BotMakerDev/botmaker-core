// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.Choice;
import com.botmaker.bot.params.Choices;
import com.botmaker.core.project.managed.ManagedHolders;
import com.botmaker.java.edit.ImportManager;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.ImportNodes;
import com.botmaker.java.grammar.SourceFormatter;
import com.botmaker.java.grammar.ValueTypes;
import com.botmaker.java.parse.BotParser;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.IExtendedModifier;
import org.eclipse.jdt.core.dom.MarkerAnnotation;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.ParameterizedType;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The rewrites that declare a bot's choice (2026-12-18, plan {@code 2026-12-12-ask-once-choices.md} phase 7): a method
 * of a {@code @Choices} class, {@code public Choice<T> name() { return Choice.from(Fact::f).ranks(Group::p); }}, as
 * {@code ChoiceReader} reads it back. Pure, like {@link PoolEdits}; {@link JavaChoices} is the half that knows files.
 */
public final class ChoiceEdits {

    private ChoiceEdits() {}

    /**
     * One choice.
     *
     * @param className  the {@code @Choices} class's simple name
     * @param name       the choice's method
     * @param element    what the lists hold: the ranked parameter's list element
     * @param factClass  the simple name of the {@code @Facts} group whose list it offers, in the same package
     * @param fact       that list's method
     * @param rankedClass the simple name of the {@code @Param} group it ranks, in the same package
     * @param ranked     that parameter's method
     */
    public record Shape(String className, String name, Type element, String factClass, String fact,
                        String rankedClass, String ranked) {
    }

    /** The source of an empty {@code @Choices} class {@code className} in {@code pack}. */
    static String emptyClass(String pack, String className) {
        AST ast = JavaLevel.LATEST.newAst();
        TypeDeclaration type = ast.newTypeDeclaration();
        type.setName(ast.newSimpleName(className));
        type.setJavadoc(ManagedHolders.javadoc(ast, List.of(
                "Choices of this bot: where a list parameter's entries are picked from, the names runs saw.")));
        MarkerAnnotation choices = ast.newMarkerAnnotation();
        choices.setTypeName(ast.newSimpleName(Choices.class.getSimpleName()));
        @SuppressWarnings("unchecked")
        List<IExtendedModifier> modifiers = type.modifiers();
        modifiers.add(choices);
        modifiers.add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
        return ManagedHolders.unit(ast, pack, ImportNodes.all(ast, Choices.class), type);
    }

    /**
     * {@code source} with {@code shape}'s method in its class: the method of that name replaced where it is, else
     * appended. Unchanged when there is no such class or an element type the grammar cannot name.
     */
    @SuppressWarnings("unchecked")
    public static String put(String source, Shape shape) {
        CompilationUnit unit = BotParser.syntax(source);
        AST ast = unit.getAST();
        TypeDeclaration type = type(unit, shape.className());
        if (type == null) return source;
        List<Name> imports = new ArrayList<>();
        ImportNodes.of(ast, Choice.class).ifPresent(choice -> ImportNodes.add(imports, choice));
        Optional<org.eclipse.jdt.core.dom.Type> element = ValueTypes.node(ast, shape.element(), imports);
        if (element.isEmpty()) return source;
        ParameterizedType returns = ast.newParameterizedType(ast.newSimpleType(ast.newSimpleName(
                Choice.class.getSimpleName())));
        returns.typeArguments().add(element.get());

        MethodInvocation from = ast.newMethodInvocation();
        from.setExpression(ast.newSimpleName(Choice.class.getSimpleName()));
        from.setName(ast.newSimpleName("from"));
        from.arguments().add(reference(ast, shape.factClass(), shape.fact()));
        MethodInvocation ranks = ast.newMethodInvocation();
        ranks.setExpression(from);
        ranks.setName(ast.newSimpleName("ranks"));
        ranks.arguments().add(reference(ast, shape.rankedClass(), shape.ranked()));

        MethodDeclaration method = ast.newMethodDeclaration();
        method.modifiers().add(ast.newModifier(Modifier.ModifierKeyword.PUBLIC_KEYWORD));
        method.setReturnType2(returns);
        method.setName(ast.newSimpleName(shape.name()));
        Block body = ast.newBlock();
        ReturnStatement ret = ast.newReturnStatement();
        ret.setExpression(ranks);
        body.statements().add(ret);
        method.setBody(body);
        MethodDeclaration was = method(type, shape.name());
        if (was != null && was.getJavadoc() != null) method.setJavadoc(JavaLevel.copy(ast, was.getJavadoc()));

        ASTRewrite rewrite = ASTRewrite.create(ast);
        if (was != null) {
            rewrite.replace(was, method, null);
        } else {
            rewrite.getListRewrite(type, TypeDeclaration.BODY_DECLARATIONS_PROPERTY).insertLast(method, null);
        }
        String written = SourceFormatter.formatChanged(JavaLevel.of(rewrite.getAST()), source,
                AstRewriteHelper.applyRewrite(rewrite, source));
        CompilationUnit reparsed = BotParser.syntax(written);
        ASTRewrite importing = ASTRewrite.create(reparsed.getAST());
        ImportManager.addImports(reparsed, importing, imports);
        return AstRewriteHelper.applyRewrite(importing, written);
    }

    private static ExpressionMethodReference reference(AST ast, String className, String method) {
        ExpressionMethodReference reference = ast.newExpressionMethodReference();
        reference.setExpression(ast.newSimpleName(className));
        reference.setName(ast.newSimpleName(method));
        return reference;
    }

    private static TypeDeclaration type(CompilationUnit unit, String name) {
        for (Object each : unit.types()) {
            if (each instanceof TypeDeclaration type && type.getName().getIdentifier().equals(name)) return type;
        }
        return null;
    }

    private static MethodDeclaration method(TypeDeclaration type, String name) {
        for (MethodDeclaration method : type.getMethods()) {
            if (method.getName().getIdentifier().equals(name) && method.parameters().isEmpty()) return method;
        }
        return null;
    }
}
