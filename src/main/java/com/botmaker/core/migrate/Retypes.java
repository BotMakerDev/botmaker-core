// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import com.botmaker.java.edit.ImportManager;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.ImportNodes;
import com.botmaker.java.grammar.SourceFormatter;
import com.botmaker.java.index.BotIndex;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.eclipse.jdt.core.dom.VariableDeclarationStatement;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A declaration a plugin's new return type left behind (2026-12-07: the SDK's {@code Button.types(…)} now gives a
 * {@code TextField}): a field or local of one variable whose value is now of a class its declared type cannot take
 * is declared as that class. The method kept its name and parameters, so nothing is broken for a rule to rewrite;
 * only the declaration's type no longer fits. Kept only when the bot breaks nowhere it did not before.
 */
public final class Retypes {

    private Retypes() {}

    /** What {@code now}'s files become with each such declaration retyped; empty when none is, or one breaks more. */
    public static Map<Path, String> of(BotIndex now) {
        int[] retypes = {0};
        Map<Path, String> rewrites = now.read(units -> {
            Map<Path, String> out = new LinkedHashMap<>();
            units.forEach((file, unit) -> {
                String source = now.sources().get(file);
                if (source == null) return;
                String written = retyped(unit, source, retypes);
                if (written != null && !written.equals(source)) out.put(file, written);
            });
            return out;
        });
        if (rewrites.isEmpty()) return Map.of();
        // Each retype ends the one error its declaration had; a use the old type fitted may fail with the same words.
        BotIndex after = now.with(rewrites);
        if (!now.introduced(after).isEmpty() || errors(after) > errors(now) - retypes[0]) return Map.of();
        return rewrites;
    }

    private static int errors(BotIndex index) {
        return index.errors().values().stream().mapToInt(List::size).sum();
    }

    /** {@code source} with its misfit declarations retyped, each counted in {@code retypes}; null when none is. */
    private static String retyped(CompilationUnit unit, String source, int[] retypes) {
        ASTRewrite rewrite = ASTRewrite.create(unit.getAST());
        List<Name> imports = new ArrayList<>();
        int before = retypes[0];
        unit.accept(new ASTVisitor() {
            @Override
            public boolean visit(FieldDeclaration field) {
                retype(field.getType(), field.fragments());
                return true;
            }

            @Override
            public boolean visit(VariableDeclarationStatement statement) {
                retype(statement.getType(), statement.fragments());
                return true;
            }

            private void retype(Type declared, List<?> fragments) {
                if (fragments.size() != 1 || declared.isVar()) return;
                VariableDeclarationFragment fragment = (VariableDeclarationFragment) fragments.getFirst();
                // Only a call into a jar: a misfit of the bot's own making is its author's, not the move's.
                if (fragment.getExtraDimensions() > 0 || !(fragment.getInitializer() instanceof MethodInvocation call)
                        || call.resolveMethodBinding() == null
                        || call.resolveMethodBinding().getDeclaringClass().isFromSource()) {
                    return;
                }
                Expression value = call;
                ITypeBinding wanted = declared.resolveBinding();
                ITypeBinding given = value.resolveTypeBinding();
                if (!fits(wanted) || !fits(given) || given.isAssignmentCompatible(wanted)) return;
                AST ast = declared.getAST();
                Type type = ast.newSimpleType(ast.newSimpleName(given.getName()));
                rewrite.replace(declared, type, null);
                ImportNodes.named(ast, given.getErasure().getBinaryName())
                        .ifPresent(name -> ImportNodes.add(imports, name));
                retypes[0]++;
            }
        });
        if (retypes[0] == before) return null;
        ImportManager.addImports(unit, rewrite, imports);
        return SourceFormatter.formatChanged(JavaLevel.of(rewrite.getAST()), source,
                AstRewriteHelper.applyRewrite(rewrite, source));
    }

    /** A plain class or interface by name: no primitive, array, generic, local or recovered type. */
    private static boolean fits(ITypeBinding type) {
        return type != null && !type.isRecovered() && (type.isClass() || type.isInterface())
                && !type.isParameterizedType() && !type.isGenericType() && !type.isLocal() && !type.isAnonymous()
                && type.getTypeArguments().length == 0;
    }
}
