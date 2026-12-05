// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.project;

import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.Block;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A group only a run writes (bot-api's {@code @Facts}) is locked whole on the canvas; a parameter group stays the user's. */
class RunWrittenTest {

    private static TypeDeclaration typeOf(String source) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setSource(source.toCharArray());
        CompilationUnit unit = (CompilationUnit) parser.createAST(null);
        return (TypeDeclaration) unit.types().getFirst();
    }

    @Test
    void factsGroupIsLocked() {
        TypeDeclaration type = typeOf("""
                package com.mybot.params.bot;
                import com.botmaker.bot.params.Facts;
                import com.botmaker.bot.params.Param;
                @Param
                @Facts
                public class Progress {
                    public int gems() { return 0; }
                }
                """);
        MethodDeclaration gems = type.getMethods()[0];
        Block body = gems.getBody();

        assertEquals(RunWritten.REASON, LockResolver.managedReason(gems, List.of()));
        assertEquals(RunWritten.REASON, LockResolver.managedReason((ASTNode) body.statements().getFirst(), List.of()));
        assertEquals(RunWritten.REASON, LockResolver.managedReason(type, List.of()));
    }

    @Test
    void anOnDemandImportOrAQualifiedNameFindsItToo() {
        TypeDeclaration star = typeOf("""
                package com.mybot.params.bot;
                import com.botmaker.bot.params.*;
                @Facts(scope = {})
                public class Progress { public int gems() { return 0; } }
                """);
        TypeDeclaration qualified = typeOf("""
                package com.mybot.params.bot;
                @com.botmaker.bot.params.Facts
                public class Progress { public int gems() { return 0; } }
                """);

        assertEquals(RunWritten.REASON, LockResolver.managedReason(star.getMethods()[0], List.of()));
        assertEquals(RunWritten.REASON, LockResolver.managedReason(qualified.getMethods()[0], List.of()));
    }

    @Test
    void aSingleTypeImportShadowsTheOthers() {
        // Java reads @Facts as the imported class, so the on-demand one never counts.
        TypeDeclaration type = typeOf("""
                package com.mybot.params.bot;
                import com.botmaker.bot.params.*;
                import com.mybot.own.Facts;
                @Facts
                public class Progress { public int gems() { return 0; } }
                """);

        assertNull(LockResolver.managedReason(type.getMethods()[0], List.of()));
    }

    @Test
    void aFileDeclaringAFactsGroupIsTheRuns(@TempDir Path dir) throws IOException {
        Path facts = Files.writeString(dir.resolve("Progress.java"), """
                package com.mybot.params.bot;
                import com.botmaker.bot.params.Facts;
                @Facts
                public class Progress { public int gems() { return 0; } }
                """);
        Path plain = Files.writeString(dir.resolve("Running.java"), """
                package com.mybot.params.bot;
                public class Running { public int rounds() { return 3; } }
                """);

        assertTrue(RunWritten.declaredIn(facts));
        assertFalse(RunWritten.declaredIn(plain));

        Files.writeString(facts, "package com.mybot.params.bot;\npublic class Progress {}\n");
        Files.setLastModifiedTime(facts, FileTime.fromMillis(Files.getLastModifiedTime(facts).toMillis() + 2000));
        assertFalse(RunWritten.declaredIn(facts));
    }

    @Test
    void plainParamGroupStaysEditable() {
        TypeDeclaration type = typeOf("""
                package com.mybot.params.bot;
                import com.botmaker.bot.params.Param;
                @Param
                public class Running {
                    public int rounds() { return 3; }
                }
                """);

        assertNull(LockResolver.managedReason(type.getMethods()[0], List.of()));
    }

    @Test
    void anAnnotationOfTheSameNameElsewhereIsNotTheMark() {
        // A class of the bot's own named Facts, in its package: no import says it is bot-api's.
        TypeDeclaration type = typeOf("""
                package com.mybot.params.bot;
                @Facts
                public class Progress { public int gems() { return 0; } }
                """);

        assertNull(LockResolver.managedReason(type.getMethods()[0], List.of()));
    }
}
