// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.migrate;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.Assignment;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.CreationReference;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.LambdaExpression;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.PostfixExpression;
import org.eclipse.jdt.core.dom.PrefixExpression;
import org.eclipse.jdt.core.dom.SuperMethodInvocation;
import org.eclipse.jdt.core.dom.SuperMethodReference;
import org.eclipse.jdt.core.dom.TypeMethodReference;

/**
 * Whether a site's part may do something when it is evaluated, so that a rule's body must put it in exactly once
 * (2026-12-16): one that holds a call, a {@code new}, an assignment, {@code ++} or {@code --}.
 *
 * <p>Some of those only build a value, and count as doing nothing: a lambda or a method reference, which only names
 * code; a record's constructor; a static method that answers its own type ({@code List.of}, {@code Duration.ofMillis},
 * a value's factory); a record's method that answers the record (a wither) or one of its components. A call whose
 * binding is not known is taken to act.
 */
final class Effects {

    private Effects() {}

    /** Whether evaluating {@code part} may do something beyond giving its value. */
    static boolean acts(Expression part) {
        boolean[] acts = {false};
        part.accept(new ASTVisitor() {
            @Override
            public boolean preVisit2(ASTNode node) {
                return !acts[0];
            }

            @Override
            public boolean visit(LambdaExpression lambda) {
                return false;
            }

            @Override
            public boolean visit(ExpressionMethodReference reference) {
                return true;
            }

            @Override
            public boolean visit(TypeMethodReference reference) {
                return false;
            }

            @Override
            public boolean visit(SuperMethodReference reference) {
                return false;
            }

            @Override
            public boolean visit(CreationReference reference) {
                return false;
            }

            @Override
            public boolean visit(Assignment assignment) {
                acts[0] = true;
                return false;
            }

            @Override
            public boolean visit(PrefixExpression prefix) {
                PrefixExpression.Operator operator = prefix.getOperator();
                if (operator == PrefixExpression.Operator.INCREMENT || operator == PrefixExpression.Operator.DECREMENT) {
                    acts[0] = true;
                }
                return true;
            }

            @Override
            public boolean visit(PostfixExpression postfix) {
                acts[0] = true;
                return false;
            }

            @Override
            public boolean visit(SuperMethodInvocation call) {
                acts[0] = true;
                return false;
            }

            @Override
            public boolean visit(MethodInvocation call) {
                if (!builds(call.resolveMethodBinding())) acts[0] = true;
                return true;
            }

            @Override
            public boolean visit(ClassInstanceCreation creation) {
                IMethodBinding constructor = creation.resolveConstructorBinding();
                if (creation.getAnonymousClassDeclaration() != null || constructor == null
                        || constructor.getDeclaringClass() == null || !constructor.getDeclaringClass().isRecord()) {
                    acts[0] = true;
                }
                return true;
            }
        });
        return acts[0];
    }

    /** Whether a call of {@code method} only builds a value: a value's factory, a record's wither or accessor. */
    private static boolean builds(IMethodBinding method) {
        if (method == null || method.getDeclaringClass() == null || method.getReturnType() == null) return false;
        ITypeBinding owner = method.getDeclaringClass().getErasure();
        ITypeBinding answers = method.getReturnType().getErasure();
        boolean own = answers.isEqualTo(owner);
        if (Modifier.isStatic(method.getModifiers())) return own;
        if (!owner.isRecord()) return false;
        if (own) return true;
        if (method.getParameterTypes().length != 0) return false;
        for (IVariableBinding component : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(component.getModifiers())
                    && component.getName().equals(method.getName())) {
                return true;
            }
        }
        return false;
    }
}
