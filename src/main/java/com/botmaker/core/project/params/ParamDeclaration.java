// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.params;

import com.botmaker.bot.params.ParamKey;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Type;

/**
 * One parameter as the bot declares it, read off its group's tree: its id, the marker its mark names, its group and its
 * method, whose type and imports a private edit of it copies.
 *
 * @param key    its id
 * @param marker the canonical name of the marker its one mark names
 * @param group  the canonical name of its group class
 * @param method its declaration, in its group's parsed unit
 */
public record ParamDeclaration(ParamKey key, String marker, String group, MethodDeclaration method) {

    /** The method's name. */
    public String name() {
        return method.getName().getIdentifier();
    }

    /** The type it returns. */
    public Type type() {
        return method.getReturnType2();
    }

    /** The group's unit, whose imports spell the type. */
    public CompilationUnit unit() {
        return (CompilationUnit) method.getRoot();
    }
}
