// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project.managed;

import com.botmaker.java.edit.ImportManager;
import com.botmaker.java.edit.helpers.AstRewriteHelper;
import com.botmaker.java.grammar.ImportNodes;
import com.botmaker.java.index.BotIndex;
import com.botmaker.plugin.api.source.ManagedValue;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.rewrite.ASTRewrite;

import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Classes whose marks name a plugin's marker by a package it left (2026-12-21: the SDK moved {@code SdkValue}). Such a
 * mark is not read, so its value counts as missing: a bind would write a blank one beside it, and a host folder would
 * refuse every write, nothing in it compiling. Told by the simple name of an imported class that is gone, not by the
 * plugin's older jar, which a plugin under a new coordinate does not have.
 */
public final class MovedMarkers {

    private MovedMarkers() {}

    /** Each class of {@code index} to follow, with the import of {@code declared}'s marker as it is now. */
    public static Map<Path, String> followed(BotIndex index, Collection<? extends ManagedValue<?>> declared) {
        Set<String> markers = new LinkedHashSet<>();
        for (ManagedValue<?> value : declared) markers.add(value.marker());
        Map<Path, String> sources = index.sources();
        return index.read(units -> {
            Map<Path, String> out = new LinkedHashMap<>();
            units.forEach((file, unit) -> {
                ASTRewrite rewrite = ASTRewrite.create(unit.getAST());
                boolean moved = false;
                for (String marker : markers) {
                    Name name = ImportNodes.named(unit.getAST(), marker).orElse(null);
                    if (name == null || !importsGone(unit, name)) continue;
                    ImportManager.addImportReplacing(unit, rewrite, name);
                    moved = true;
                }
                if (moved) out.put(file, AstRewriteHelper.applyRewrite(rewrite, sources.get(file)));
            });
            return out;
        });
    }

    /** Whether {@code unit} imports another class of {@code marker}'s simple name, one not on its classpath. */
    private static boolean importsGone(CompilationUnit unit, Name marker) {
        for (Object each : unit.imports()) {
            ImportDeclaration imported = (ImportDeclaration) each;
            if (imported.isStatic() || imported.isOnDemand() || ImportNodes.same(imported.getName(), marker)
                    || !ImportNodes.simple(imported.getName()).equals(ImportNodes.simple(marker))) continue;
            IBinding binding = imported.resolveBinding();
            if (binding == null || binding.isRecovered()) return true;
        }
        return false;
    }
}
