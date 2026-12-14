// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.core.project.managed.JavaManagedSource;
import com.botmaker.java.edit.ImportManager;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.parse.JavaLevel;
import com.botmaker.java.grammar.SourceFormatter;
import com.botmaker.java.grammar.JavaValue;
import com.botmaker.core.project.params.JavaParameterSource;
import com.botmaker.java.parse.BotParser;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.ReturnStatement;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;

/**
 * The one rewrite a plugin's window performs on the file it shipped — one source in, one source out.
 *
 * <p><b>One expression, and that is the whole write surface.</b> {@link ASTRewrite} replaces the node the
 * {@code return} holds and copies the rest of the file through untouched, so the comments, the javadoc, the
 * helper methods and the author's own formatting survive a save, and a {@code git diff} after drawing a flow
 * is one hunk. Nothing here adds a method, deletes one or reorders anything: the file is the user's from the
 * moment it was copied in.
 *
 * <p><b>Pure, like {@code JavaParameterEdits}</b>, and it answers the source unchanged whenever it cannot do
 * what was asked — no such class, no such method, a body that is not a single return. The caller compares
 * and reports; nothing here throws, because a window that takes the project down with it is worse than one
 * that declines a click.
 */
public final class JavaManagedEdits {

    private JavaManagedEdits() {}

    /**
     * Replaces the expression {@code className.methodName()} returns with {@code expression}'s tree, adding
     * the imports it names. One already imported, or in the file's own package, is skipped.
     *
     * <p>No expression answers the source unchanged: a method that returns nothing is not something this can
     * write, and emptying one is not an edit anybody asked for.
     */
    public static String setValue(String source, String className, String methodName, JavaValue expression) {
        if (expression == null) return source;
        CompilationUnit unit = BotParser.syntax(source);
        AST ast = unit.getAST();
        ASTRewrite rewrite = ASTRewrite.create(ast);
        boolean[] found = {false};

        unit.accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration method) {
                if (!method.getName().getIdentifier().equals(methodName)) return false;
                if (!className.equals(JavaParameterSource.enclosingTypeName(method))) return false;
                if (JavaManagedSource.returnedExpression(method) == null) return false;
                ReturnStatement returned = (ReturnStatement) method.getBody().statements().getFirst();
                found[0] = true;
                rewrite.set(returned, ReturnStatement.EXPRESSION_PROPERTY, expression.copyInto(ast), null);
                return false;
            }
        });
        if (!found[0]) return source;
        // Appended in the value's order, never sorted into the author's block; an import of another type by the
        // same simple name goes (2026-11-29), as a type a plugin moved to another package left behind.
        expression.imports().forEach(each -> ImportManager.addImportReplacing(unit, rewrite, each));
        return SourceFormatter.formatValue(JavaLevel.of(rewrite.getAST()), source, AstRewriteHelper.applyRewrite(rewrite, source));
    }
}
