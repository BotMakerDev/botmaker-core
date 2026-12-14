// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core;

import com.botmaker.java.grammar.JavaValue;
import com.botmaker.java.parse.JavaLevel;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.Name;

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/** A test's imports: nodes built from the names it writes, and a value's read back as text to compare. */
public final class TestImports {

    private TestImports() {}

    /** Each of {@code names} as an import node of a fresh tree. */
    public static List<Name> nodes(String... names) {
        AST ast = JavaLevel.LATEST.newAst();
        return Stream.of(names).map(ast::newName).toList();
    }

    /** {@code value}'s imports, as text. */
    public static List<String> names(JavaValue value) {
        return names(value.imports());
    }

    /** {@code imports} as text. */
    public static List<String> names(Collection<? extends Name> imports) {
        return imports.stream().map(Name::getFullyQualifiedName).toList();
    }
}
